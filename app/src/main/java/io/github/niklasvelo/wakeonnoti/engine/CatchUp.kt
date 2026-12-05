package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.Stamps
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * What came while the notification listener was disconnected (AutoAI task #1402).
 *
 * Android hands a listener only what is posted while it is bound; after a reconnect all it can read
 * is what is showing. Up to 0.4.1 all of that counted as known, so a wake-up message that came
 * during an outage never rang. Now the last time the listener was surely connected is kept
 * ([markLive]: every notification it is handed or sees removed, the doctor's check every 2 minutes,
 * a disconnect, a finished reconnect). What shows at a reconnect and was posted after that ([plan])
 * goes through the rules like a live notification, dedupe and cooldown included, if it is at most
 * [MAX_AGE_MS] old. An older one fires nothing, neither alarm nor webhook: the limit holds for the
 * notification, before any rule. The log says which rules it would have fired.
 *
 * The stamp moves with every notification, so it is written at most once a minute ([Stamps], AutoAI
 * task #1420): exact while the process lives and at a disconnect, up to a minute behind after the
 * process was killed. Behind, never ahead: nothing is missed, but what was handed over live in that
 * last minute and still shows counts as having come during the outage.
 *
 * Nothing rings twice:
 * - a notification handed to the listener moved the stamp past its post time, so it is known;
 * - should the killed process not have written that: what fired is remembered at once, and so is
 *   what a rule fits but was held back as no news ([heldBack], for the next process only). A cooldown
 *   needs no memory, as it is judged by the post time again;
 * - one an app re-posts unchanged during the outage (apps do, on any update of theirs) is no news to
 *   [Dedupe] while the process lives. When the process went too - the usual outage, the system or
 *   the phone maker's battery manager killed it - what fired, and what was given up as too old, is
 *   remembered here by key and content ([handled]). A removal seen live forgets it ([forget]): a
 *   re-alert after a dismissal fires again.
 * - the rules' cooldowns ([lastFired]) are kept here as well, so they hold across that restart.
 * - what was posted before the clock was set back looks newer than a stamp taken since. A post time
 *   more than [CLOCK_SLACK_MS] ahead of the clock gives that away: it is known, not caught up. (One
 *   that came during an outage in which the clock was set back is lost with it.)
 *
 * Two clocks. The stamp and the age limit go by the wall clock, as they are compared with Android's
 * post times. A cooldown goes by [monotonic], which nobody can set: by the wall clock, setting it
 * back held the rule until the clock had caught up (AutoAI task #1431).
 *
 * Lives in this phone's own state (shared_prefs, never in a backup), as hashes: no notification text.
 * No Android in here, so tests reach it.
 */
class CatchUp(
    private val state: State,
    private val stamps: Stamps,
    /** The clock since boot, as [NotiEvent.elapsed]: SystemClock.elapsedRealtime on the phone. */
    private val monotonic: () -> Long,
    /** Which boot [monotonic] counts from (Settings.Global.BOOT_COUNT); -1 if Android does not say. */
    private val bootCount: () -> Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** Where the memory is kept: SharedPreferences on the phone, a map in tests. */
    interface State {
        fun getString(key: String): String?
        fun putString(key: String, value: String)
    }

    data class Plan(
        /** Posted before the stamp or before the clock was set back, or [handled]: a re-post of these is no news. */
        val known: List<NotiEvent> = emptyList(),
        /** Came during the outage, at most [MAX_AGE_MS] old: through the rules, oldest first. */
        val replay: List<NotiEvent> = emptyList(),
        /** Came during the outage, older: fires nothing. */
        val tooOld: List<NotiEvent> = emptyList(),
    )

    /** When a rule last fired, by both clocks: [time] the wall clock, [elapsed] the clock since boot number [boot]. */
    private data class Firing(val time: Long, val elapsed: Long, val boot: Int)

    /** Between [connected] and [caughtUp]: what came during the outage is not handled yet, so the stamp holds. */
    private var catchingUp = false

    /** Key hash + ":" + content hash of what fired or was given up ([handled]), oldest first. Read on first use. */
    private val handledIds: MutableList<String> by lazy {
        state.getString(KEY_HANDLED).orEmpty().split(',').filter { it.isNotEmpty() }.toMutableList()
    }

    /**
     * Those of [handledIds] this process added by [heldBack]. [plan] passes over them: they are there
     * for a next process; this one has the exact stamp and [Dedupe], which may still let them through.
     */
    private val heldHere = HashSet<String>()

    /**
     * Whether a rule fits, by all of a notification but its key and times ([judgedAs]), under
     * [judgedRules]: so that [heldBack] does not match re-posts again. A player's come every second,
     * each pattern costs a thread, and one that is given up must not run twice on the same text
     * ([PatternGuard]).
     */
    private val fitting = object : LinkedHashMap<NotiEvent, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<NotiEvent, Boolean>?) = size > MAX_JUDGED
    }
    private var judgedRules: List<Rule> = emptyList()

    /** Rule id -> when it last fired, kept as [time, elapsed, boot]. Read on first use. */
    private val cooldowns: MutableMap<String, Firing> by lazy {
        val out = LinkedHashMap<String, Firing>()
        runCatching {
            val o = JSONObject(state.getString(KEY_COOLDOWNS) ?: "{}")
            o.keys().forEach { id ->
                // a plain number is from a build between 0.4.1 and this form, none of them released
                val a = o.optJSONArray(id) ?: return@forEach
                out[id] = Firing(a.getLong(0), a.getLong(1), a.getInt(2))
            }
        }
        out
    }

    /** The last time the listener was surely connected; null before this was ever kept. */
    val liveUntil: Long? @Synchronized get() = stamps.get(KEY_LIVE)

    /**
     * The listener is connected now, and has been handed everything posted until now. [flush]:
     * written now, not up to a minute later - for the rare moments, a disconnect or a reconnect.
     */
    @Synchronized
    fun markLive(flush: Boolean = false) {
        if (!catchingUp) stamps.set(KEY_LIVE, clock(), flush)
    }

    /**
     * The listener connected: the stamp from before, held until [caughtUp]. The first thing in
     * onListenerConnected - from there on the doctor sees the listener live and would move it.
     */
    @Synchronized
    fun connected(): Long? {
        catchingUp = true
        return stamps.get(KEY_LIVE)
    }

    /** What showed at the reconnect is handled: from here on the listener is handed what comes. */
    @Synchronized
    fun caughtUp() {
        catchingUp = false
        markLive(flush = true)
    }

    /** Splits what shows at a reconnect. Each event's [NotiEvent.time] is its post time. */
    @Synchronized
    fun plan(active: List<NotiEvent>, since: Long?, now: Long = clock()): Plan {
        // no stamp: the first start of a version that keeps one, nothing tells new from known
        if (since == null) return Plan(known = active)
        // far ahead of the clock: posted before it was set back, so neither the stamp nor the age says
        // anything. The cooldown cannot be counted on to hold these: it runs on, whatever the clock does
        val (missed, known) = active.partition {
            it.time > since && it.time - now <= CLOCK_SLACK_MS && !(handled(it) && idOf(it) !in heldHere)
        }
        val (replay, tooOld) = missed.partition { now - it.time <= MAX_AGE_MS }
        return Plan(known, replay.sortedBy { it.time }, tooOld)
    }

    /** [ruleId] fired for [e]: for its cooldown, and so that [e] unchanged is never caught up. */
    @Synchronized
    fun fired(ruleId: String, e: NotiEvent) {
        // only ever forward: one caught up late does not take back a later firing
        val last = lastFired(ruleId)
        if (last == null || e.elapsed >= last) cooldowns[ruleId] = Firing(e.time, e.elapsed, bootCount())
        while (cooldowns.size > MAX_RULES) cooldowns.remove(cooldowns.keys.minByOrNull { lastFired(it)!! }!!)
        val kept = JSONObject()
        cooldowns.forEach { (id, f) -> kept.put(id, JSONArray().put(f.time).put(f.elapsed).put(f.boot)) }
        state.putString(KEY_COOLDOWNS, kept.toString())
        remember(e)
    }

    /**
     * [e] came during an outage, would have fired, and was too old: given up for good. An app that
     * re-posts it unchanged after the next process death would otherwise have it fire then, late.
     */
    @Synchronized
    fun gaveUp(e: NotiEvent) = remember(e)

    /** [e] without what differs from one post of the same notification to the next. */
    private fun judgedAs(e: NotiEvent) = e.copy(key = "", time = 0, elapsed = 0)

    /** What the rules made of [e]: whether one of [rules] fits it ([RuleVerdict.fits]). */
    @Synchronized
    fun judged(e: NotiEvent, rules: List<Rule>, fits: Boolean) {
        if (rules != judgedRules) {
            fitting.clear()
            judgedRules = rules
        }
        fitting[judgedAs(e)] = fits
    }

    /**
     * [e] was handed over and nothing fired: no news, or its call fired already. If a rule fits it,
     * it must not be caught up after a process death that took the newest stamp with it: it would
     * ring then. Written once per key and content, however often it is posted. The rules are asked
     * only about what they have not [judged]; [gaveUp] hears as from [Matcher.whyNot].
     */
    @Synchronized
    fun heldBack(e: NotiEvent, rules: List<Rule>, gaveUp: (Rule, pattern: String, why: String) -> Unit = { _, _, _ -> }) {
        if (handled(e)) return
        val fits = fitting[judgedAs(e)]?.takeIf { rules == judgedRules }
            ?: rules.any { rule ->
                rule.enabled && Matcher.whyNot(rule, e) { pattern, why -> gaveUp(rule, pattern, why) } == null
            }.also { judged(e, rules, it) }
        if (fits && remember(e)) heldHere += idOf(e)
    }

    /** Whether [e] with this key and this content fired already, was given up or held back. */
    @Synchronized
    fun handled(e: NotiEvent): Boolean = e.key.isNotEmpty() && idOf(e) in handledIds

    /** True when [e] was not in the memory yet. */
    private fun remember(e: NotiEvent): Boolean {
        if (e.key.isEmpty()) return false
        val id = idOf(e)
        heldHere -= id  // fired or given up counts in this process too; [heldBack] adds it again
        if (id in handledIds) return false
        handledIds += id
        while (handledIds.size > MAX_HANDLED) heldHere -= handledIds.removeAt(0)
        saveHandled()
        return true
    }

    /**
     * When [ruleId] last fired, on the clock of [NotiEvent.elapsed]; null if it never did.
     *
     * Within the boot it fired in, that is what was kept, whatever the wall clock was set to since.
     * After a reboot only the wall clock tells how long ago it was. It was before this boot though,
     * so at least as long as the phone is up: the answer is never above 0, and even with the clock
     * set back a cooldown is over one cooldown after the boot.
     */
    @Synchronized
    fun lastFired(ruleId: String): Long? {
        val f = cooldowns[ruleId] ?: return null
        val up = monotonic()
        // without a boot count, a kept time ahead of the clock since boot still tells a reboot
        if (f.boot == bootCount() && f.elapsed <= up) return f.elapsed
        return up - maxOf(clock() - f.time, up)
    }

    /** Dismissed or cancelled, seen live: the next post under this key may fire again. */
    @Synchronized
    fun forget(key: String) {
        val prefix = hash(key) + ":"
        heldHere.removeAll { it.startsWith(prefix) }
        if (handledIds.removeAll { it.startsWith(prefix) }) saveHandled()
    }

    private fun saveHandled() = state.putString(KEY_HANDLED, handledIds.joinToString(","))

    private fun idOf(e: NotiEvent) = hash(e.key) + ":" + hash(e.fingerprint)

    companion object {
        /** A caught-up notification fires only up to this age (Niklas, 2026-12-05). */
        const val MAX_AGE_MS = 30 * 60_000L
        /** How far ahead of the clock a post time may be and still count: a small correction of the clock. */
        const val CLOCK_SLACK_MS = 60_000L
        const val MAX_HANDLED = 50
        const val MAX_RULES = 100
        const val MAX_JUDGED = 100
        const val KEY_LIVE = "listenerLiveUntil"
        const val KEY_HANDLED = "handledRecently"
        const val KEY_COOLDOWNS = "rulesFiredAt"

        /** What a reconnect did with what came during the outage, for the log. */
        fun outcome(replayed: Int, tooOld: Int): String {
            fun went(n: Int) = if (n == 1) "went through the rules as if it had just come" else "went through the rules as if they had just come"
            fun old(n: Int) = (if (n == 1) "was" else "were") + " older than 30 minutes and fired nothing"
            return when {
                tooOld == 0 -> (if (replayed == 1) "It " else "They ") + went(replayed) + "."
                replayed == 0 -> (if (tooOld == 1) "It " else "They ") + old(tooOld) + "."
                else -> "$replayed ${went(replayed)}; $tooOld ${old(tooOld)}."
            }
        }

        /** Whole minutes between [e]'s post and [now], for the log. */
        fun minutesOld(e: NotiEvent, now: Long) = ((now - e.time) / 60_000L).coerceAtLeast(0)

        private fun hash(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
                .take(8).joinToString("") { "%02x".format(it) }
    }
}
