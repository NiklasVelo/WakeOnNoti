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
 */
class ClockSetBackTest {
    private val sec = 1_000L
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

        fun noti(key: String, text: String) =
            NotiEvent(pkg = "org.example.chat", appName = "Chat", title = "Anna", text = text, key = key, time = wall, elapsed = up)

        /** RuleEngine's path: null when the rule fired, else why not. */
        fun post(key: String = "a", text: String = "wake up"): String? {
            val e = noti(key, text)
            if (!dedupe.isNew(e)) return "no news"
            val why = RuleVerdict.whyNot(rule, e, calls) { catchUp.lastFired(it) }
            if (why == null) catchUp.fired(rule.id, e)
            return why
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
}
