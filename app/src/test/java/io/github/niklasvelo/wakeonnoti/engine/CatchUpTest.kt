package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What came while the listener was disconnected (AutoAI task #1402): the stamp it catches up from,
 * the 30-minute limit, and that nothing rings twice - also when the process died with the outage.
 */
class CatchUpTest {
    /** SharedPreferences in the phone; what a restarted process finds again. */
    private class MapState : CatchUp.State {
        val longs = HashMap<String, Long>()
        val strings = HashMap<String, String>()
        override fun getLong(key: String) = longs[key]
        override fun putLong(key: String, value: Long) { longs[key] = value }
        override fun getString(key: String) = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
    }

    private val t0 = 1_800_000_000_000L
    private val min = 60_000L

    private fun noti(key: String, text: String, at: Long, title: String = "Anna") =
        NotiEvent(pkg = "org.example.chat", appName = "Chat", title = title, text = text, key = key, time = at)

    private val wake = Rule(id = "wake", keywords = listOf("wake up"))

    /**
     * RuleEngine's path without Android, as NotiListener drives it: what rang, as "rule: text".
     * [restart] is the process dying - only [state] (the prefs) survives.
     */
    private inner class Phone(var rules: List<Rule> = listOf(wake)) {
        val state = MapState()
        var now = t0
        var catchUp = CatchUp(state) { now }
        var dedupe = Dedupe()
        val rang = mutableListOf<String>()

        fun restart() {
            catchUp = CatchUp(state) { now }
            dedupe = Dedupe()
        }

        /** onNotificationPosted: handed over live, a moment after it was posted. */
        fun posted(e: NotiEvent) {
            catchUp.markLive()
            handle(e)
        }

        fun removed(key: String) {
            catchUp.markLive()
            dedupe.forget(key)
            catchUp.forget(key)
        }

        /** onListenerConnected with [active] showing, and onConnected after it. */
        fun reconnect(active: List<NotiEvent>): CatchUp.Plan {
            val since = catchUp.connected()
            val plan = catchUp.plan(active, since, now)
            dedupe.seed(plan.known + plan.tooOld)
            plan.tooOld.filter { e -> rules.any { Matcher.matches(it, e) } }.forEach { catchUp.gaveUp(it) }
            plan.replay.forEach { handle(it) }
            catchUp.caughtUp()
            return plan
        }

        private fun handle(e: NotiEvent) {
            if (!dedupe.isNew(e)) return
            rules.filter { r ->
                Matcher.matches(r, e) && catchUp.lastFired(r.id).let { last ->
                    r.cooldownSec <= 0 || last == null || e.time - last >= r.cooldownSec * 1000L
                }
            }.forEach { r ->
                catchUp.fired(r.id, e, e.time)
                rang += "${r.id}: ${e.text}"
            }
        }
    }

    // ---------------------------------------------------------------- the stamp --

    @Test
    fun `the stamp is the clock at each sign of life, and a restarted process finds it`() {
        val state = MapState()
        var now = t0
        val c = CatchUp(state) { now }
        assertNull(c.liveUntil)
        c.markLive()
        assertEquals(t0, c.liveUntil)
        now += 2 * min
        c.markLive()
        assertEquals(t0 + 2 * min, CatchUp(state) { now }.liveUntil)
    }

    @Test
    fun `while a reconnect catches up the stamp holds, and moves on once it is done`() {
        val state = MapState()
        var now = t0
        val c = CatchUp(state) { now }
        c.markLive()
        now += 20 * min
        assertEquals(t0, c.connected())
        c.markLive()  // the doctor's check, seeing the new connection live already
        assertEquals(t0, c.liveUntil)
        c.caughtUp()
        assertEquals(t0 + 20 * min, c.liveUntil)
        now += min
        c.markLive()
        assertEquals(t0 + 21 * min, c.liveUntil)
    }

    @Test
    fun `without a stamp nothing is caught up, so the update from a version without one rings nothing twice`() {
        val c = CatchUp(MapState()) { t0 }
        val showing = listOf(noti("a", "wake up", t0 - min), noti("b", "hello", t0 - 2 * min))
        val plan = c.plan(showing, c.connected(), t0)
        assertEquals(showing, plan.known)
        assertTrue(plan.replay.isEmpty())
        assertTrue(plan.tooOld.isEmpty())
    }

    // ---------------------------------------------------------- the age limit --

    @Test
    fun `what came after the stamp goes through the rules oldest first, what came before is known`() {
        val c = CatchUp(MapState()) { t0 }
        val since = t0 - 20 * min
        val before = noti("a", "old", since - min)
        val atStamp = noti("b", "at the stamp", since)
        val later = noti("c", "later", t0 - 5 * min)
        val earlier = noti("d", "earlier", t0 - 15 * min)
        val plan = c.plan(listOf(before, atStamp, later, earlier), since, t0)
        assertEquals(listOf(before, atStamp), plan.known)
        assertEquals(listOf(earlier, later), plan.replay)
        assertTrue(plan.tooOld.isEmpty())
    }

    @Test
    fun `a caught-up notification fires up to 30 minutes old, not a millisecond older`() {
        val c = CatchUp(MapState()) { t0 }
        val since = t0 - 3 * 60 * min
        val edge = noti("a", "wake up", t0 - 30 * min)
        val over = noti("b", "wake up", t0 - 30 * min - 1)
        val plan = c.plan(listOf(edge, over), since, t0)
        assertEquals(listOf(edge), plan.replay)
        assertEquals(listOf(over), plan.tooOld)
        assertTrue(plan.known.isEmpty())
        assertEquals(30L, CatchUp.minutesOld(over, t0))
    }

    @Test
    fun `a wake-up older than 30 minutes rings nothing, also not when it is re-posted after the next outage`() {
        val p = Phone()
        p.posted(noti("x", "hello", p.now))
        val wakeUp = noti("w", "wake up", p.now + min)
        p.now += 45 * min
        val plan = p.reconnect(listOf(wakeUp))
        assertEquals(listOf(wakeUp), plan.tooOld)
        assertTrue(p.rang.isEmpty())
        // the process dies, the app re-posts it unchanged meanwhile: still given up, never late
        p.restart()
        p.now += 10 * min
        p.reconnect(listOf(wakeUp.copy(time = p.now - min)))
        assertTrue(p.rang.isEmpty())
    }

    @Test
    fun `the log says what the reconnect did, in the right number`() {
        assertEquals("It went through the rules as if it had just come.", CatchUp.outcome(1, 0))
        assertEquals("They went through the rules as if they had just come.", CatchUp.outcome(2, 0))
        assertEquals("It was older than 30 minutes and fired nothing.", CatchUp.outcome(0, 1))
        assertEquals("They were older than 30 minutes and fired nothing.", CatchUp.outcome(0, 3))
        assertEquals(
            "1 went through the rules as if it had just come; 2 were older than 30 minutes and fired nothing.",
            CatchUp.outcome(1, 2),
        )
    }

    // --------------------------------------------------------- nothing twice --

    @Test
    fun `a wake-up that came during the outage rings once, also if Android hands it over live after the reconnect`() {
        val p = Phone()
        val before = noti("a", "wake up early", p.now)
        p.posted(before)
        assertEquals(listOf("wake: wake up early"), p.rang)
        p.now += 5 * min  // the listener is gone from here on
        val during = noti("b", "wake up now", p.now)
        p.now += 10 * min
        p.reconnect(listOf(before, during))
        assertEquals(listOf("wake: wake up early", "wake: wake up now"), p.rang)
        p.posted(during)
        assertEquals(2, p.rang.size)
    }

    @Test
    fun `what was handed over live is never caught up, as each one moves the stamp past its post time`() {
        val p = Phone()
        val seen = noti("a", "wake up", p.now)
        p.now += 1_000
        p.posted(seen)
        p.restart()  // killed: no disconnect, nothing in memory
        p.now += 20 * min
        val plan = p.reconnect(listOf(seen))
        assertEquals(listOf(seen), plan.known)
        assertEquals(1, p.rang.size)
    }

    @Test
    fun `an unchanged re-post during the outage does not ring again, with the process alive or not`() {
        for (killed in listOf(false, true)) {
            val p = Phone()
            p.posted(noti("a", "wake up", p.now))
            p.now += 5 * min
            if (killed) p.restart()
            // the app updates it in place, same words, new post time
            val repost = noti("a", "wake up", p.now)
            p.now += 5 * min
            p.reconnect(listOf(repost))
            assertEquals("killed=$killed", listOf("wake: wake up"), p.rang)
        }
    }

    @Test
    fun `new words under the same key during the outage ring, as they would live`() {
        val p = Phone()
        p.posted(noti("chat", "wake up", p.now))
        p.restart()
        p.now += 5 * min
        val next = noti("chat", "wake up please", p.now)
        p.now += 5 * min
        p.reconnect(listOf(next))
        assertEquals(listOf("wake: wake up", "wake: wake up please"), p.rang)
    }

    @Test
    fun `dismissed and posted again during the outage rings again, as a re-alert does live`() {
        val p = Phone()
        p.posted(noti("a", "wake up", p.now))
        p.now += min
        p.removed("a")
        p.restart()
        p.now += 5 * min
        val again = noti("a", "wake up", p.now)
        p.now += min
        p.reconnect(listOf(again))
        assertEquals(listOf("wake: wake up", "wake: wake up"), p.rang)
    }

    @Test
    fun `a copy of the same words under another key within 30 seconds is one event, caught up too`() {
        val p = Phone()
        p.posted(noti("x", "hello", p.now))
        p.now += min
        val phone = noti("a", "wake up", p.now)
        val watch = noti("b", "wake up", p.now + 10_000)
        p.now += 5 * min
        p.reconnect(listOf(watch, phone))
        assertEquals(listOf("wake: wake up"), p.rang)
    }

    @Test
    fun `a rule's cooldown holds across the process restart, counted from the post times`() {
        val p = Phone(listOf(wake.copy(cooldownSec = 600)))
        p.posted(noti("a", "wake up", p.now))
        p.restart()
        val tooSoon = noti("b", "wake up again", p.now + 5 * min)
        val afterIt = noti("c", "wake up at last", p.now + 11 * min)
        p.now += 15 * min
        p.reconnect(listOf(afterIt, tooSoon))
        assertEquals(listOf("wake: wake up", "wake: wake up at last"), p.rang)
    }

    @Test
    fun `a reconnect with nothing missed rings nothing`() {
        val p = Phone()
        p.posted(noti("a", "wake up", p.now))
        p.now += 2 * min
        p.catchUp.markLive()  // the doctor's check
        p.restart()
        p.now += 30 * 60 * min
        val plan = p.reconnect(listOf(noti("a", "wake up", t0)))
        assertTrue(plan.replay.isEmpty() && plan.tooOld.isEmpty())
        assertEquals(1, p.rang.size)
    }

    // ---------------------------------------------------------------- memory --

    @Test
    fun `the memory keeps hashes and times, never a notification's words`() {
        val p = Phone()
        p.posted(noti("0|org.example.chat|1|null|10100", "wake up", p.now, title = "Anna Beispiel"))
        val kept = p.state.strings.values.joinToString(" ")
        for (word in listOf("wake up", "Anna", "Beispiel", "org.example", "10100")) assertFalse(word, kept.contains(word))
        assertEquals(t0, p.catchUp.lastFired("wake"))
    }

    @Test
    fun `the memory is capped, the oldest goes first`() {
        val c = CatchUp(MapState()) { t0 }
        val all = (0..CatchUp.MAX_HANDLED).map { noti("k$it", "wake up", t0) }
        all.forEach { c.fired("wake", it, t0) }
        assertFalse(c.handled(all.first()))
        assertTrue(all.drop(1).all { c.handled(it) })
    }

    @Test
    fun `a rule's last firing only moves forward`() {
        val state = MapState()
        val c = CatchUp(state) { t0 }
        c.fired("wake", noti("a", "wake up", t0), t0)
        c.fired("wake", noti("b", "wake up", t0 - min), t0 - min)
        assertEquals(t0, CatchUp(state) { t0 }.lastFired("wake"))
        assertNull(c.lastFired("other"))
    }

    @Test
    fun `an event without a key is never remembered, only its rule's firing`() {
        val c = CatchUp(MapState()) { t0 }
        val sample = noti("", "wake up", t0)
        c.fired("wake", sample, t0)
        assertFalse(c.handled(sample))
        assertEquals(t0, c.lastFired("wake"))
    }
}
