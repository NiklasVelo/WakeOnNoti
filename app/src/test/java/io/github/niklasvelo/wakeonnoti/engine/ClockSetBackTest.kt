package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.Stamps
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's clock set back (AutoAI task #1431): cooldowns and the 30 seconds after a dismissal go
 * by the clock since boot, which nobody can set, so neither lasts until the wall clock has caught up.
 * Nor does the time a reconnect catches up from (task #1434): what came after the clock was set back
 * during an outage, or since a reboot, is caught up.
 */
class ClockSetBackTest {
    private val sec = 1_000L
    private val min = 60 * sec
    private val day = 86_400 * sec

    private class MapState : CatchUp.State, Stamps.State {
        val longs = HashMap<String, Long>()
        val strings = HashMap<String, String>()
        override fun getLong(key: String) = longs[key]
        override fun putLongs(values: Map<String, Long>) { longs.putAll(values) }
        override fun getString(key: String) = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
    }

    /** A phone with both its clocks: [wall] can be set to anything, [up] only runs on, until a reboot. */
    private class Phone(cooldownSec: Int = 60, var boot: Int = 7, var up: Long = 500_000L) {
        val rule = Rule(id = "wake", keywords = listOf("wake"), cooldownSec = cooldownSec)
        var wall = 1_800_000_000_000L
        val state = MapState()
        val calls = CallTracker()
        var catchUp = start()
        var dedupe = Dedupe()

        private fun start() = CatchUp(state, Stamps(state), { up }, { boot }) { wall }

        fun pass(ms: Long) {
            wall += ms
            up += ms
        }

        /** What rang, by text. */
        val rang = mutableListOf<String>()

        fun noti(key: String, text: String) =
            NotiEvent(pkg = "org.example.chat", appName = "Chat", title = "Anna", text = text, key = key, time = wall, elapsed = up)

        /** RuleEngine's path: null when the rule fired, else why not. */
        fun post(key: String = "a", text: String = "wake up"): String? = handle(noti(key, text))

        private fun handle(e: NotiEvent): String? {
            if (!dedupe.isNew(e)) {
                catchUp.heldBack(e, listOf(rule))
                return "no news"
            }
            val why = RuleVerdict.whyNot(rule, e, calls) { catchUp.lastFired(it) }
            if (why == null) {
                catchUp.fired(rule.id, e)
                rang += e.text
            }
            return why
        }

        /** onNotificationPosted: a sign of life, then RuleEngine's path. Returns what was posted. */
        fun handed(key: String, text: String): NotiEvent {
            catchUp.markLive()
            return noti(key, text).also { handle(it) }
        }

        /** onListenerDisconnected: the stamp is written at once. */
        fun disconnect() = catchUp.markLive(flush = true)

        /** onListenerConnected with [showing], as RuleEngine.onConnected goes on. */
        fun reconnect(showing: List<NotiEvent>): CatchUp.Plan {
            val since = catchUp.connected()
            val plan = catchUp.plan(showing, since, wall)
            dedupe.seed(plan.known + plan.tooOld)
            plan.replay.forEach { handle(it) }
            catchUp.caughtUp()
            return plan
        }

        fun dismiss(key: String = "a") = dedupe.forget(key)

        fun restartProcess() {
            catchUp = start()
            dedupe = Dedupe()
        }

        /** Off for [off], then up for [since]. The boot count stays -1 where Android does not give one. */
        fun reboot(off: Long, since: Long) {
            wall += off + since
            up = since
            if (boot >= 0) boot++
            restartProcess()
        }
    }

    // ----------------------------------------------------------- within a boot --

    @Test
    fun `a clock set back does not stretch a cooldown`() {
        val p = Phone()
        assertNull(p.post("a"))
        p.pass(10 * sec)
        p.wall -= day
        assertEquals("cooldown", p.post("b", "wake 2"))
        p.pass(50 * sec - 1)
        assertEquals("cooldown", p.post("c", "wake 3"))
        p.pass(1)
        assertNull(p.post("d", "wake 4"))
    }

    @Test
    fun `a clock set forward does not cut a cooldown short`() {
        val p = Phone()
        assertNull(p.post("a"))
        p.wall += day
        p.pass(59 * sec)
        assertEquals("cooldown", p.post("b", "wake 2"))
    }

    @Test
    fun `a firing after the clock was set back is the last one from then on`() {
        val p = Phone()
        assertNull(p.post("a"))
        p.wall -= day
        p.pass(60 * sec)
        assertNull(p.post("b", "wake 2"))
        p.pass(30 * sec)
        assertEquals("cooldown", p.post("c", "wake 3"))
        p.pass(30 * sec)
        assertNull(p.post("d", "wake 4"))
    }

    @Test
    fun `a clock set back does not hold what was dismissed longer than 30 seconds`() {
        val p = Phone(cooldownSec = 0)
        assertNull(p.post())
        p.dismiss()
        p.wall -= day
        p.pass(30 * sec)
        assertEquals("no news", p.post())
        p.pass(1)
        assertNull(p.post())
    }

    @Test
    fun `nor the same words under another key`() {
        val p = Phone(cooldownSec = 0)
        assertNull(p.post("a"))
        p.wall -= day
        p.pass(31 * sec)
        assertNull(p.post("b"))
    }

    @Test
    fun `a restarted process holds the cooldown by the clock since boot as well`() {
        val p = Phone()
        assertNull(p.post("a"))
        p.restartProcess()
        p.wall -= day
        p.pass(30 * sec)
        assertEquals("cooldown", p.post("b", "wake 2"))
        p.pass(30 * sec)
        assertNull(p.post("c", "wake 3"))
    }

    // ---------------------------------------------------------- across a reboot --

    @Test
    fun `after a reboot the wall clock tells how long ago the rule fired`() {
        val p = Phone()
        assertNull(p.post("a"))
        p.reboot(off = 10 * sec, since = 20 * sec)
        assertEquals("cooldown", p.post("b", "wake 2"))
        p.pass(30 * sec)
        assertNull(p.post("c", "wake 3"))
    }

    @Test
    fun `with the clock set back across a reboot, a cooldown is over one cooldown after the boot`() {
        val p = Phone()
        assertNull(p.post("a"))
        p.reboot(off = 5 * sec, since = 10 * sec)
        p.wall -= day
        assertEquals("cooldown", p.post("b", "wake 2"))
        p.pass(50 * sec - 1)
        assertEquals("cooldown", p.post("c", "wake 3"))
        p.pass(1)
        assertNull(p.post("d", "wake 4"))
    }

    @Test
    fun `a reboot is told by the boot count, also once the phone has been up longer than back then`() {
        val p = Phone(up = 5 * sec)
        assertNull(p.post("a"))
        p.reboot(off = 3600 * sec, since = 30 * sec)
        // taken for the same boot, this would read as 25 seconds ago
        assertNull(p.post("b", "wake 2"))
    }

    @Test
    fun `without a boot count a cooldown still holds, and a reboot that shows is still one`() {
        val p = Phone(boot = -1)
        assertNull(p.post("a"))
        p.wall -= day
        p.pass(30 * sec)
        assertEquals("cooldown", p.post("b", "wake 2"))
        p.wall += day
        // up for less than when it fired: a reboot, so the wall clock counts
        p.reboot(off = 3600 * sec, since = 30 * sec)
        assertNull(p.post("c", "wake 3"))
    }

    // ------------------------------------------------------------------ kept --

    @Test
    fun `a firing is kept by both clocks with the boot number`() {
        val p = Phone()
        assertNull(p.post("a"))
        val kept = JSONObject(p.state.strings.getValue(CatchUp.KEY_COOLDOWNS)).getJSONArray("wake")
        assertEquals(listOf(p.wall, p.up, 7L), (0 until kept.length()).map { kept.getLong(it) })
    }

    // --------------------------------------------------------------- caught up --

    @Test
    fun `what a reconnect finds is as old by the clock since boot as its post time says`() {
        val p = Phone()
        val read = p.noti("a", "wake up")
        val caught = read.postedAt(p.wall - 40 * sec)
        assertEquals(p.wall - 40 * sec, caught.time)
        assertEquals(p.up - 40 * sec, caught.elapsed)
        // a post time ahead of the clock (set back since the post) counts as just posted, not as later than now
        val ahead = read.postedAt(p.wall + day)
        assertEquals(p.wall + day, ahead.time)
        assertEquals(p.up, ahead.elapsed)
    }

    @Test
    fun `copies caught up together are judged by how far apart they were posted`() {
        val p = Phone()
        fun posted(key: String, ago: Long) = p.noti(key, "wake up").postedAt(p.wall - ago)
        val d = Dedupe()
        assertTrue(d.isNew(posted("a", 100 * sec)))
        assertFalse(d.isNew(posted("b", 90 * sec)))
        assertTrue(d.isNew(posted("c", 60 * sec)))
    }

    // ------------------------------------------------ the catch-up stamp (#1434) --

    @Test
    fun `the stamp is kept by both clocks with the boot number`() {
        val p = Phone()
        p.handed("x", "hello")
        assertEquals(p.wall, p.state.longs[CatchUp.KEY_LIVE])
        assertEquals(p.up, p.state.longs[CatchUp.KEY_LIVE_ELAPSED])
        assertEquals(7L, p.state.longs[CatchUp.KEY_LIVE_BOOT])
    }

    @Test
    fun `a clock set back during an outage does not hide what came in it`() {
        for (killed in listOf(false, true)) {
            val p = Phone(cooldownSec = 0)
            p.handed("x", "hello")
            p.pass(min)
            p.disconnect()
            p.pass(min)
            p.wall -= day
            p.pass(min)
            val during = p.noti("w", "wake up")
            p.pass(5 * min)
            if (killed) p.restartProcess()
            val plan = p.reconnect(listOf(during))
            assertEquals("killed=$killed", listOf(during), plan.replay)
            assertEquals("killed=$killed", listOf("wake up"), p.rang)
        }
    }

    @Test
    fun `also with the stamp a killed process had not written yet`() {
        val p = Phone(cooldownSec = 0)
        p.handed("x", "hello")
        p.pass(40 * sec)
        p.handed("y", "hi")  // held only: within the minute of the last write
        p.restartProcess()
        p.wall -= day
        p.pass(min)
        val during = p.noti("w", "wake up")
        p.pass(min)
        p.reconnect(listOf(during))
        assertEquals(listOf("wake up"), p.rang)
    }

    @Test
    fun `what rang before the outage does not ring again, the clock set back a day or a little during a long one`() {
        for ((back, outage) in listOf(day to 5 * min, 10 * min to 25 * min)) for (killed in listOf(false, true)) {
            val p = Phone(cooldownSec = 0)
            val seen = p.handed("a", "wake up")
            p.pass(min)
            p.disconnect()
            p.wall -= back
            p.pass(outage)
            if (killed) p.restartProcess()
            p.reconnect(listOf(seen))
            assertEquals("back=$back killed=$killed", listOf("wake up"), p.rang)
        }
    }

    @Test
    fun `a small correction of the clock leaves the stamp as the wall clock read it`() {
        val p = Phone()
        p.handed("x", "hello")
        p.pass(min)
        p.disconnect()
        val stamp = p.wall
        p.wall -= 2 * sec
        p.pass(5 * min)
        assertEquals(stamp, p.catchUp.connected())
    }

    @Test
    fun `a clock set forward during an outage still catches up what came before the change`() {
        val p = Phone(cooldownSec = 0)
        p.handed("x", "hello")
        p.pass(min)
        p.disconnect()
        p.pass(2 * min)
        val before = p.noti("v", "wake up early")
        p.pass(min)
        p.wall += 10 * min
        p.pass(5 * min)
        val after = p.noti("w", "wake up now")
        p.pass(min)
        assertEquals(listOf(before, after), p.reconnect(listOf(after, before)).replay)
        assertEquals(listOf("wake up early", "wake up now"), p.rang)
    }

    @Test
    fun `after a reboot with the clock right, the stamp is the wall clock's`() {
        val p = Phone(cooldownSec = 0)
        p.handed("x", "hello")
        p.pass(min)
        p.disconnect()
        val stamp = p.wall
        p.reboot(off = 10 * min, since = 30 * sec)
        assertEquals(stamp, p.catchUp.connected())
    }

    @Test
    fun `with the clock set back across a reboot, what came since the boot is caught up`() {
        for (boot in listOf(7, -1)) {
            val p = Phone(boot = boot, cooldownSec = 0)
            p.handed("x", "hello")
            p.pass(min)
            p.disconnect()
            p.reboot(off = 10 * sec, since = 20 * sec)
            p.wall -= day
            val after = p.noti("w", "wake up")
            p.pass(10 * sec)
            assertEquals("boot=$boot", listOf(after), p.reconnect(listOf(after)).replay)
            assertEquals("boot=$boot", listOf("wake up"), p.rang)
        }
    }

    @Test
    fun `a stamp a build before this one kept by the wall clock alone counts as it did, and is then replaced`() {
        val p = Phone(cooldownSec = 0)
        val earlier = p.noti("e", "wake up early")
        p.pass(min)
        p.state.longs[CatchUp.KEY_LIVE] = p.wall
        p.restartProcess()
        p.pass(2 * min)
        val during = p.noti("w", "wake up now")
        p.pass(min)
        val plan = p.reconnect(listOf(during, earlier))
        assertEquals(listOf(earlier), plan.known)
        assertEquals(listOf(during), plan.replay)
        assertEquals(p.up, p.state.longs[CatchUp.KEY_LIVE_ELAPSED])
        assertEquals(7L, p.state.longs[CatchUp.KEY_LIVE_BOOT])
    }

    @Test
    fun `such a stamp ahead of the clock says nothing, and holds nothing back after it`() {
        val p = Phone(cooldownSec = 0)
        p.state.longs[CatchUp.KEY_LIVE] = p.wall + day
        p.restartProcess()
        val showing = p.noti("a", "wake up")
        p.pass(min)
        assertEquals(listOf(showing), p.reconnect(listOf(showing)).known)
        assertTrue(p.rang.isEmpty())
        // the reconnect wrote a whole stamp: the next outage is caught up
        p.pass(min)
        p.disconnect()
        p.pass(min)
        val during = p.noti("w", "wake up now")
        p.pass(min)
        p.restartProcess()
        assertEquals(listOf(during), p.reconnect(listOf(showing, during)).replay)
        assertEquals(listOf("wake up now"), p.rang)
    }
}
