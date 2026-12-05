package io.github.niklasvelo.wakeonnoti.engine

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
 * Nothing rings twice:
 * - a notification handed to the listener moved the stamp past its post time, so it is known;
 * - one an app re-posts unchanged during the outage (apps do, on any update of theirs) is no news to
 *   [Dedupe] while the process lives. When the process went too - the usual outage, the system or
 *   the phone maker's battery manager killed it - what fired, and what was given up as too old, is
 *   remembered here by key and content ([handled]). A removal seen live forgets it ([forget]): a
 *   re-alert after a dismissal fires again.
 * - the rules' cooldowns ([lastFired]) are kept here as well, so they hold across that restart.
 *
 * Lives in this phone's own state (shared_prefs, never in a backup), as hashes: no notification text.
 * No Android in here, so tests reach it.
 */
class CatchUp(private val state: State, private val clock: () -> Long = System::currentTimeMillis) {

    /** Where the stamp and the memory are kept: SharedPreferences on the phone, a map in tests. */
    interface State {
        fun getLong(key: String): Long?
        fun putLong(key: String, value: Long)
        fun getString(key: String): String?
        fun putString(key: String, value: String)
    }

    data class Plan(
        /** Posted before the stamp, or [handled] already: a re-post of these is no news. */
        val known: List<NotiEvent> = emptyList(),
        /** Came during the outage, at most [MAX_AGE_MS] old: through the rules, oldest first. */
        val replay: List<NotiEvent> = emptyList(),
        /** Came during the outage, older: fires nothing. */
        val tooOld: List<NotiEvent> = emptyList(),
    )

    /** Between [connected] and [caughtUp]: what came during the outage is not handled yet, so the stamp holds. */
    private var catchingUp = false

    /** Key hash + ":" + content hash of what fired or was given up ([handled]), oldest first. Read on first use. */
    private val handledIds: MutableList<String> by lazy {
        state.getString(KEY_HANDLED).orEmpty().split(',').filter { it.isNotEmpty() }.toMutableList()
    }

    /** Rule id -> when it last fired. Read on first use. */
    private val cooldowns: MutableMap<String, Long> by lazy {
        val out = LinkedHashMap<String, Long>()
        runCatching {
            val o = JSONObject(state.getString(KEY_COOLDOWNS) ?: "{}")
            o.keys().forEach { out[it] = o.getLong(it) }
        }
        out
    }

    /** The last time the listener was surely connected; null before this was ever kept. */
    val liveUntil: Long? @Synchronized get() = state.getLong(KEY_LIVE)

    /** The listener is connected now, and has been handed everything posted until now. */
    @Synchronized
    fun markLive() {
        if (!catchingUp) state.putLong(KEY_LIVE, clock())
    }

    /**
     * The listener connected: the stamp from before, held until [caughtUp]. The first thing in
     * onListenerConnected - from there on the doctor sees the listener live and would move it.
     */
    @Synchronized
    fun connected(): Long? {
        catchingUp = true
        return state.getLong(KEY_LIVE)
    }

    /** What showed at the reconnect is handled: from here on the listener is handed what comes. */
    @Synchronized
    fun caughtUp() {
        catchingUp = false
        markLive()
    }

    /** Splits what shows at a reconnect. Each event's [NotiEvent.time] is its post time. */
    @Synchronized
    fun plan(active: List<NotiEvent>, since: Long?, now: Long = clock()): Plan {
        // no stamp: the first start of a version that keeps one, nothing tells new from known
        if (since == null) return Plan(known = active)
        val (missed, known) = active.partition { it.time > since && !handled(it) }
        val (replay, tooOld) = missed.partition { now - it.time <= MAX_AGE_MS }
        return Plan(known, replay.sortedBy { it.time }, tooOld)
    }

    /** [ruleId] fired for [e] at [at]: for its cooldown, and so that [e] unchanged is never caught up. */
    @Synchronized
    fun fired(ruleId: String, e: NotiEvent, at: Long) {
        cooldowns[ruleId] = maxOf(cooldowns[ruleId] ?: at, at)
        while (cooldowns.size > MAX_RULES) cooldowns.remove(cooldowns.minByOrNull { it.value }!!.key)
        state.putString(KEY_COOLDOWNS, JSONObject().apply { cooldowns.forEach { (id, t) -> put(id, t) } }.toString())
        remember(e)
    }

    /**
     * [e] came during an outage, would have fired, and was too old: given up for good. An app that
     * re-posts it unchanged after the next process death would otherwise have it fire then, late.
     */
    @Synchronized
    fun gaveUp(e: NotiEvent) = remember(e)

    /** Whether a rule fired for [e] with this key and this content already, or it was given up. */
    @Synchronized
    fun handled(e: NotiEvent): Boolean = e.key.isNotEmpty() && idOf(e) in handledIds

    private fun remember(e: NotiEvent) {
        if (e.key.isEmpty()) return
        val id = idOf(e)
        if (id in handledIds) return
        handledIds += id
        while (handledIds.size > MAX_HANDLED) handledIds.removeAt(0)
        saveHandled()
    }

    @Synchronized
    fun lastFired(ruleId: String): Long? = cooldowns[ruleId]

    /** Dismissed or cancelled, seen live: the next post under this key may fire again. */
    @Synchronized
    fun forget(key: String) {
        val prefix = hash(key) + ":"
        if (handledIds.removeAll { it.startsWith(prefix) }) saveHandled()
    }

    private fun saveHandled() = state.putString(KEY_HANDLED, handledIds.joinToString(","))

    private fun idOf(e: NotiEvent) = hash(e.key) + ":" + hash(e.fingerprint)

    companion object {
        /** A caught-up notification fires only up to this age (Niklas, 2026-12-05). */
        const val MAX_AGE_MS = 30 * 60_000L
        const val MAX_HANDLED = 50
        const val MAX_RULES = 100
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
