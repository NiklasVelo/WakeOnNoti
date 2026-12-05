package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.Stamps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What RuleEngine asks about every rule: does it fire, and if not, why. Above all the cooldown. */
class RuleVerdictTest {
    private val t0 = 1_800_000_000_000L
    private val sec = 1_000L
    private val rule = Rule(id = "wake", keywords = listOf("wake"))
    private val minute = rule.copy(cooldownSec = 60)

    private fun noti(text: String = "wake up", at: Long = t0, key: String = "a", category: String = "") =
        NotiEvent(pkg = "org.example.chat", appName = "Chat", title = "Anna", text = text, key = key, category = category, time = at)

    private fun why(rule: Rule, e: NotiEvent, calls: CallTracker = CallTracker(), lastFired: Long? = null) =
        RuleVerdict.whyNot(rule, e, calls) { lastFired }

    @Test
    fun `a rule that fits fires`() {
        assertNull(why(rule, noti()))
    }

    @Test
    fun `a rule that is off says so, whatever else would keep it from firing`() {
        assertEquals("off", why(minute.copy(enabled = false), noti("hello"), lastFired = t0))
    }

    @Test
    fun `why a rule does not fit comes before its cooldown`() {
        assertEquals("its words are not in it", why(minute, noti("hello"), lastFired = t0))
        assertEquals("another app", why(minute.copy(apps = listOf("org.example.mail")), noti(), lastFired = t0))
    }

    @Test
    fun `a rule fits when it fires or only holds back what it fired for`() {
        val calls = CallTracker()
        val call = noti("wake: incoming call", category = NotiEvent.CATEGORY_CALL)
        calls.fired(rule.id, call)
        assertTrue(RuleVerdict.fits(why(rule, noti())))
        assertTrue(RuleVerdict.fits(why(minute, noti(), lastFired = t0)))
        assertTrue(RuleVerdict.fits(why(rule, call, calls)))
        assertFalse(RuleVerdict.fits(why(rule.copy(enabled = false), noti())))
        assertFalse(RuleVerdict.fits(why(rule, noti("hello"))))
    }

    // -------------------------------------------------------------- cooldown --

    @Test
    fun `a cooldown holds until it is over, to the millisecond`() {
        assertEquals("cooldown", why(minute, noti(at = t0), lastFired = t0))
        assertEquals("cooldown", why(minute, noti(at = t0 + 60 * sec - 1), lastFired = t0))
        assertNull(why(minute, noti(at = t0 + 60 * sec), lastFired = t0))
    }

    @Test
    fun `a rule that never fired is not cooling down`() {
        assertNull(why(minute, noti(), lastFired = null))
    }

    @Test
    fun `without a cooldown the last firing is not even asked for`() {
        for (seconds in listOf(0, -5)) {
            val verdict = RuleVerdict.whyNot(rule.copy(cooldownSec = seconds), noti(), CallTracker()) {
                throw AssertionError("asked for $it")
            }
            assertNull("$seconds", verdict)
        }
    }

    @Test
    fun `each rule cools down by itself`() {
        val fired = mapOf("wake" to t0)
        val other = minute.copy(id = "other")
        assertEquals("cooldown", RuleVerdict.whyNot(minute, noti(at = t0 + sec), CallTracker(), lastFired = fired::get))
        assertNull(RuleVerdict.whyNot(other, noti(at = t0 + sec), CallTracker(), lastFired = fired::get))
    }

    @Test
    fun `a cooldown longer than an Int of milliseconds does not overflow`() {
        // about 35 days; 3 000 000 000 ms do not fit into an Int
        val long = rule.copy(cooldownSec = 3_000_000)
        assertEquals("cooldown", why(long, noti(at = t0 + 3_000_000_000L - 1), lastFired = t0))
        assertNull(why(long, noti(at = t0 + 3_000_000_000L), lastFired = t0))
    }

    @Test
    fun `the cooldown counts to the notification's time, which for a caught-up one is its post time`() {
        // posted 10 s after the last firing, handled whenever the listener is back
        assertEquals("cooldown", why(minute, noti(at = t0 + 10 * sec), lastFired = t0))
        assertNull(why(minute, noti(at = t0 + 90 * sec), lastFired = t0))
    }

    @Test
    fun `the cooldown is measured by the clock since boot, not by the wall clock`() {
        fun posted(wall: Long, up: Long) = noti(at = wall).copy(elapsed = up)
        // the last firing was at 100 s up; the wall clock was set back a day, or forward one, since
        for (wall in listOf(t0 - 86_400 * sec, t0 + 86_400 * sec)) {
            assertEquals("cooldown", why(minute, posted(wall, 160 * sec - 1), lastFired = 100 * sec))
            assertNull(why(minute, posted(wall, 160 * sec), lastFired = 100 * sec))
        }
    }

    @Test
    fun `with CatchUp's memory a cooldown holds across a restart of the process`() {
        val state = object : CatchUp.State, Stamps.State {
            val kept = HashMap<String, Any>()
            override fun getLong(key: String) = kept[key] as Long?
            override fun putLongs(values: Map<String, Long>) { kept.putAll(values) }
            override fun getString(key: String) = kept[key] as String?
            override fun putString(key: String, value: String) { kept[key] = value }
        }
        CatchUp(state, Stamps(state), { t0 }, { 1 }) { t0 }.fired(minute.id, noti())
        val restarted = CatchUp(state, Stamps(state), { t0 + 30 * sec }, { 1 }) { t0 + 30 * sec }
        val verdict = { at: Long -> RuleVerdict.whyNot(minute, noti("wake again", at = at), CallTracker()) { restarted.lastFired(it) } }
        assertEquals("cooldown", verdict(t0 + 30 * sec))
        assertNull(verdict(t0 + 60 * sec))
    }

    // ----------------------------------------------------------------- calls --

    @Test
    fun `a call fires a rule once, said before any cooldown`() {
        val calls = CallTracker()
        val call = noti("wake: incoming call", category = NotiEvent.CATEGORY_CALL)
        assertNull(why(minute, call, calls))
        calls.fired(minute.id, call)
        fun later(seconds: Long, key: String = "a") =
            noti("wake: incoming call", at = t0 + seconds * sec, key = key, category = NotiEvent.CATEGORY_CALL)
        assertEquals("fired for this call already", why(minute, later(1), calls, lastFired = t0))
        assertEquals("fired for this call already", why(minute, later(3600), calls, lastFired = t0))
        // the next call is a new one, but the rule may still be cooling down
        val next = later(10, key = "b")
        assertEquals("cooldown", why(minute, next, calls, lastFired = t0))
    }
}
