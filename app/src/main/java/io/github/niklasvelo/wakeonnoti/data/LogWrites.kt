package io.github.niklasvelo.wakeonnoti.data

/**
 * When log.json is written (AutoAI task #1432). Every write rewrites the whole file (200 entries).
 * Up to 0.4.1 each entry brought one within 3 s, so a music player that changes its notification every
 * few seconds had it rewritten every 3 s.
 *
 * - An entry that only says a notification came ([LogKind.NOTIFICATION]) is written within [soon] if
 *   the last write was [every] ago or longer, else [every] after that write, together with whatever
 *   came meanwhile. A single notification goes out as quickly as before. A stream of them makes one
 *   write a minute.
 * - Any other entry (fired, error, info) is written within [soon], and takes the waiting ones along.
 * - [flush] writes what waits at once. It is for the moments after which the process may end without
 *   another word: the listener going, the app leaving the screen, a crash, an update's install.
 *
 * The entries themselves are in memory from the moment they are added, so the log screen always shows
 * them. Only a process killed outright (no callback: force stop, an install from outside, the system
 * killing it while the listener is bound) loses what waits: notification entries of up to [every].
 *
 * [now] is the clock [schedule] waits by: the executor's (System.nanoTime, which stops in deep sleep).
 * A write is due by its own clock and nothing else. A write that starts takes all that was added before
 * it. One added while it runs gets a write of its own.
 *
 * No Android in here, so tests reach it.
 */
class LogWrites(
    private val now: () -> Long,
    private val schedule: (delayMs: Long, run: () -> Unit) -> Unit,
    private val write: () -> Unit,
    private val soon: Long = SOON_MS,
    private val every: Long = EVERY_MS,
) {
    /** When the write that is scheduled runs, by [now]; null: nothing waits. */
    private var due: Long? = null

    /** When the last write started, by [now]. */
    private var lastWrite: Long? = null

    /** An entry of [kind] was added. */
    @Synchronized
    fun added(kind: LogKind) {
        val t = now()
        var at = t + soon
        if (kind == LogKind.NOTIFICATION) lastWrite?.let { at = maxOf(at, it + every) }
        if (due?.let { it <= at } == true) return
        writeAt(at, t)
    }

    /** Writes what waits, at once. Nothing waits: nothing is written. */
    @Synchronized
    fun flush() {
        if (due != null) changed()
    }

    /** The log changed as a whole (cleared): written at once, whether anything waited or not. */
    @Synchronized
    fun changed() {
        val t = now()
        writeAt(t, t)
    }

    private fun writeAt(at: Long, t: Long) {
        due = at
        // a later write scheduled before stays in the queue; it is no longer due and writes nothing
        schedule(at - t) { run(at) }
    }

    private fun run(at: Long) {
        synchronized(this) {
            if (due != at) return
            // before the write: what is added from here on schedules a write of its own
            due = null
            lastWrite = now()
        }
        write()
    }

    companion object {
        const val SOON_MS = 3_000L
        const val EVERY_MS = 60_000L
    }
}
