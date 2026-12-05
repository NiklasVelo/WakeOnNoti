package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.Stamps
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
    private class MapState : CatchUp.State, Stamps.State {
        val longs = HashMap<String, Long>()
        val strings = HashMap<String, String>()
        var longWrites = 0
        var stringWrites = 0
        override fun getLong(key: String) = longs[key]
        override fun putLongs(values: Map<String, Long>) { longs.putAll(values); longWrites++ }
        override fun getString(key: String) = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value; stringWrites++ }
    }

    /**
     * A process's own: what it holds in memory is gone with it, [state] stays. Nobody sets the clock
     * and nobody reboots here, so both clocks are [now] (ClockSetBackTest does otherwise).
     */
    private fun catchUpOn(state: MapState = MapState(), now: () -> Long) = CatchUp(state, Stamps(state), now, { 1 }, now)

    private val t0 = 1_800_000_000_000L
    private val min = 60_000L

    private fun noti(key: String, text: String, at: Long, title: String = "Anna") =
        NotiEvent(pkg = "org.example.chat", appName = "Chat", title = title, text = text, key = key, time = at)

    /** The same notification posted again at [time], by both clocks (a copy would keep the old [NotiEvent.elapsed]). */
    private fun NotiEvent.again(time: Long) = copy(time = time, elapsed = time)

    private val wake = Rule(id = "wake", keywords = listOf("wake up"))

    /**
     * RuleEngine's path without Android, as NotiListener drives it: what rang, as "rule: text".
     * [restart] is the process dying - only [state] (the prefs) survives.
     */
    private inner class Phone(var rules: List<Rule> = listOf(wake)) {
        val state = MapState()
        var now = t0
        var stamps = Stamps(state)
        var catchUp = CatchUp(state, stamps, { now }, { 1 }) { now }
        var dedupe = Dedupe()
        var calls = CallTracker()
        val rang = mutableListOf<String>()

        fun restart() {
            stamps = Stamps(state)
            catchUp = CatchUp(state, stamps, { now }, { 1 }) { now }
            dedupe = Dedupe()
            calls = CallTracker()
        }

        /** onNotificationPosted: handed over live, a moment after it was posted. */
        fun posted(e: NotiEvent) {
            stamps.hold("lastNotificationAt", now)
            catchUp.markLive()
            handle(e)
        }

        fun removed(key: String) {
            catchUp.markLive()
            dedupe.forget(key)
            calls.forget(key)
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
            if (!dedupe.isNew(e)) return catchUp.heldBack(e, rules)
            val verdicts = rules.map { r -> r to RuleVerdict.whyNot(r, e, calls) { catchUp.lastFired(it) } }
            catchUp.judged(e, rules, verdicts.any { RuleVerdict.fits(it.second) })
            val fits = verdicts.filter { it.second == null }.map { it.first }
            if (fits.isEmpty() && e.isCall) catchUp.heldBack(e, rules)
            fits.forEach { r ->
                calls.fired(r.id, e)
                catchUp.fired(r.id, e)
                rang += "${r.id}: ${e.text}"
            }
        }
    }

    // ---------------------------------------------------------------- the stamp --

    @Test
    fun `the stamp is the clock at each sign of life, and a restarted process finds it`() {
        val state = MapState()
        var now = t0
        val c = catchUpOn(state) { now }
        assertNull(c.liveUntil)
        c.markLive()
        assertEquals(t0, c.liveUntil)
        now += 2 * min
        c.markLive()
        assertEquals(t0 + 2 * min, catchUpOn(state) { now }.liveUntil)
    }

    @Test
    fun `while a reconnect catches up the stamp holds, and moves on once it is done`() {
        val state = MapState()
        var now = t0
        val c = catchUpOn(state) { now }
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
        val c = catchUpOn(MapState()) { t0 }
        val showing = listOf(noti("a", "wake up", t0 - min), noti("b", "hello", t0 - 2 * min))
        val plan = c.plan(showing, c.connected(), t0)
        assertEquals(showing, plan.known)
        assertTrue(plan.replay.isEmpty())
        assertTrue(plan.tooOld.isEmpty())
    }

    // ---------------------------------------------------------- the age limit --

    @Test
    fun `what came after the stamp goes through the rules oldest first, what came before is known`() {
        val c = catchUpOn(MapState()) { t0 }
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
        val c = catchUpOn(MapState()) { t0 }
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
    fun `what was posted before the clock was set back is not caught up, though it looks newer than the stamp`() {
        val c = catchUpOn { t0 }
        // set back a day, and the stamp taken since: the old one still shows its post time of the old clock
        val since = t0 - 5 * min
        val old = noti("a", "wake up", t0 + 24 * 60 * min)
        val farAhead = noti("b", "wake up", t0 + CatchUp.CLOCK_SLACK_MS + 1)
        val during = noti("c", "wake up now", t0 - min)
        // a small correction of the clock must not lose what just came
        val justAhead = noti("d", "wake up!", t0 + CatchUp.CLOCK_SLACK_MS)
        val plan = c.plan(listOf(old, farAhead, during, justAhead), since, t0)
        assertEquals(listOf(old, farAhead), plan.known)
        assertEquals(listOf(during, justAhead), plan.replay)
        assertTrue(plan.tooOld.isEmpty())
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
        p.reconnect(listOf(wakeUp.again(p.now - min)))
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
    fun `what was handed over live and written is never caught up, being posted before the stamp`() {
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

    // ------------------------------------------- written once a minute (#1420) --

    @Test
    fun `a player posting every second writes the stamps once a minute, its rule's memory only once`() {
        val p = Phone(listOf(Rule(id = "any")))
        repeat(180) {
            p.posted(noti("music", "Song", p.now, title = "Player"))
            p.now += 1_000
        }
        assertEquals(listOf("any: Song"), p.rang)
        assertEquals(3, p.state.longWrites)
        assertEquals(2, p.state.stringWrites)  // the firing: cooldown and memory
        assertEquals(t0 + 2 * min, p.state.longs[CatchUp.KEY_LIVE])
        assertEquals(t0 + 2 * min, p.state.longs["lastNotificationAt"])
    }

    @Test
    fun `new words every second under a cooldown write no memory beyond the firing`() {
        val p = Phone(listOf(Rule(id = "any", cooldownSec = 3600)))
        repeat(180) {
            p.posted(noti("music", "second $it", p.now, title = "Player"))
            p.now += 1_000
        }
        assertEquals(1, p.rang.size)
        assertEquals(3, p.state.longWrites)
        assertEquals(2, p.state.stringWrites)
    }

    @Test
    fun `what no rule fits is not remembered`() {
        val p = Phone()
        repeat(3) { p.posted(noti("a", "hello", p.now)) }
        assertEquals(0, p.state.stringWrites)
        val c = catchUpOn(MapState()) { t0 }
        val e = noti("a", "wake up", t0)
        c.heldBack(e, listOf(wake.copy(enabled = false), wake.copy(apps = listOf("org.example.other"))))
        assertFalse(c.handled(e))
        c.heldBack(e, listOf(wake))
        assertTrue(c.handled(e))
    }

    @Test
    fun `what the rules have judged is not matched again, until they change`() {
        val c = catchUpOn(MapState()) { t0 }
        val e = noti("a", "wake up", t0)
        val rules = listOf(wake)
        // told here that none fits, so that one asked again would show
        c.judged(e, rules, fits = false)
        // a later post of the same: its times differ, both of them, and it is the same all the same
        c.heldBack(e.again(t0 + 1_000), rules)
        c.heldBack(e.copy(key = "b"), rules)
        assertFalse(c.handled(e))
        assertFalse(c.handled(e.copy(key = "b")))
        // another content is asked, and so is everything once the rules are others
        c.heldBack(e.copy(text = "wake up now"), rules)
        assertTrue(c.handled(e.copy(text = "wake up now")))
        c.heldBack(e, listOf(wake.copy(cooldownSec = 60)))
        assertTrue(c.handled(e))
    }

    @Test
    fun `the running process catches up from the exact time, not from the written one`() {
        val p = Phone()
        p.posted(noti("a", "hello", p.now))
        p.now += 50_000
        val seen = noti("b", "wake up", p.now)
        p.posted(seen)
        assertEquals(t0, p.state.longs[CatchUp.KEY_LIVE])
        assertEquals(t0 + 50_000, p.catchUp.connected())
    }

    @Test
    fun `a disconnect and a finished reconnect are written at once`() {
        val state = MapState()
        var now = t0
        val c = catchUpOn(state) { now }
        c.markLive()
        now += 10_000
        c.markLive(flush = true)  // onListenerDisconnected
        assertEquals(t0 + 10_000, state.longs[CatchUp.KEY_LIVE])
        now += 10_000
        c.connected()
        c.caughtUp()
        assertEquals(t0 + 20_000, state.longs[CatchUp.KEY_LIVE])
    }

    @Test
    fun `killed with an older stamp, what fired in that minute does not ring again, what came after does`() {
        val p = Phone()
        p.posted(noti("x", "hello", p.now))
        p.now += 40_000
        val seen = noti("a", "wake up", p.now)
        p.posted(seen)
        p.restart()
        assertEquals(t0, p.catchUp.liveUntil)
        val during = noti("b", "wake up now", p.now + 5_000)
        p.now += 5 * min
        p.reconnect(listOf(seen, during))
        assertEquals(listOf("wake: wake up", "wake: wake up now"), p.rang)
    }

    @Test
    fun `killed with an older stamp, one known from before and posted again does not ring`() {
        val p = Phone()
        val standing = noti("s", "wake up", p.now - 10 * min)
        p.reconnect(listOf(standing))  // the first start: all that shows is known
        p.now += 5 * min
        p.posted(noti("x", "hello", p.now))
        p.now += 30_000
        val again = standing.again(p.now)
        p.posted(again)
        p.restart()
        p.now += min
        assertEquals(listOf(again), p.reconnect(listOf(again)).known)
        assertTrue(p.rang.isEmpty())
    }

    @Test
    fun `killed with an older stamp, one posted again after its rule's cooldown does not ring`() {
        val p = Phone(listOf(wake.copy(cooldownSec = 600)))
        p.posted(noti("a", "wake up", p.now))
        p.now += 5 * min
        val held = noti("b", "wake up again", p.now)
        p.posted(held)
        p.now += 5 * min + 30_000
        p.posted(noti("x", "hello", p.now))
        p.now += 20_000
        val again = held.again(p.now)  // unchanged: no news, though the cooldown is over
        p.posted(again)
        p.restart()
        p.now += min
        p.reconnect(listOf(again))
        assertEquals(listOf("wake: wake up"), p.rang)
    }

    @Test
    fun `killed with an older stamp, a call updated while ringing does not ring again`() {
        val p = Phone(listOf(Rule(id = "any")))
        val ringing = noti("c", "Incoming call", p.now, title = "Unknown").copy(category = NotiEvent.CATEGORY_CALL)
        p.posted(ringing)
        p.now += 10_000
        val named = ringing.copy(title = "Anna").again(p.now)
        p.posted(named)
        p.restart()
        p.now += min
        p.reconnect(listOf(named))
        assertEquals(listOf("any: Incoming call"), p.rang)
    }

    @Test
    fun `killed with an older stamp, the copy held back within 30 seconds does not ring`() {
        val p = Phone()
        p.posted(noti("x", "hello", p.now))
        p.now += 10_000
        val phone = noti("a", "wake up", p.now)
        p.posted(phone)
        p.now += 10_000
        val watch = noti("b", "wake up", p.now)
        p.posted(watch)
        p.restart()
        p.now += min
        p.reconnect(listOf(phone, watch))
        assertEquals(listOf("wake: wake up"), p.rang)
    }

    @Test
    fun `back within 30 seconds still only waits, an outage of the running process may ring it`() {
        val p = Phone()
        p.posted(noti("a", "wake up", p.now))
        p.now += 5_000
        p.removed("a")
        p.now += 5_000
        val back = noti("a", "wake up", p.now)
        p.posted(back)
        assertEquals(1, p.rang.size)
        p.now += 5 * min  // the listener is gone, the process is not
        p.reconnect(listOf(back.again(p.now - min)))
        assertEquals(listOf("wake: wake up", "wake: wake up"), p.rang)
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
        val c = catchUpOn(MapState()) { t0 }
        val all = (0..CatchUp.MAX_HANDLED).map { noti("k$it", "wake up", t0) }
        all.forEach { c.fired("wake", it) }
        assertFalse(c.handled(all.first()))
        assertTrue(all.drop(1).all { c.handled(it) })
    }

    @Test
    fun `a rule's last firing only moves forward`() {
        val state = MapState()
        val c = catchUpOn(state) { t0 }
        c.fired("wake", noti("a", "wake up", t0))
        c.fired("wake", noti("b", "wake up", t0 - min))
        assertEquals(t0, catchUpOn(state) { t0 }.lastFired("wake"))
        assertNull(c.lastFired("other"))
    }

    @Test
    fun `an event without a key is never remembered, only its rule's firing`() {
        val c = catchUpOn(MapState()) { t0 }
        val sample = noti("", "wake up", t0)
        c.fired("wake", sample)
        assertFalse(c.handled(sample))
        assertEquals(t0, c.lastFired("wake"))
    }
}
