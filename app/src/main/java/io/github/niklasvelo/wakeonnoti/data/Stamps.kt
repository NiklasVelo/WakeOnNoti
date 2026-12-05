package io.github.niklasvelo.wakeonnoti.data

/**
 * Times that move with every notification - a music player posts one a second (AutoAI task #1420):
 * held in memory, and written only once one of them is [every] ahead of what is stored, all of them
 * in one write. So a running process reads them exactly, and a restarted one finds them less than
 * [every] behind - never ahead. Whoever reads one after a restart has to bear that.
 *
 * No Android in here, so tests reach it.
 */
class Stamps(private val state: State, private val every: Long = EVERY_MS) {

    /** Where they are kept: SharedPreferences on the phone, a map in tests. */
    interface State {
        fun getLong(key: String): Long?
        /** One write for all of [values]. */
        fun putLongs(values: Map<String, Long>)
    }

    /** What this process set, written or not. */
    private val held = LinkedHashMap<String, Long>()

    @Synchronized
    fun get(key: String): Long? = held[key] ?: state.getLong(key)

    /** In memory only: goes out with the next write. */
    @Synchronized
    fun hold(key: String, time: Long) {
        held[key] = time
    }

    /** [hold], and then writes what is held if that is due, or in any case with [flush]. */
    fun set(key: String, time: Long, flush: Boolean = false) = set(mapOf(key to time), flush)

    /**
     * [set] for values that belong together, such as one [Moment]'s: as they are held together and
     * every write takes all that is held, what is stored is always one of these sets, never a mix.
     */
    @Synchronized
    fun set(values: Map<String, Long>, flush: Boolean = false) {
        held.putAll(values)
        if (!flush && held.none { due(it.key, it.value) }) return
        val changed = held.filter { state.getLong(it.key) != it.value }
        if (changed.isNotEmpty()) state.putLongs(changed)
    }

    /**
     * Not stored yet, [every] ahead of what is, or behind it: the clock was set back, or (the clock
     * since boot) the phone rebooted.
     */
    private fun due(key: String, time: Long): Boolean {
        val stored = state.getLong(key) ?: return true
        return time - stored !in 0 until every
    }

    companion object {
        const val EVERY_MS = 60_000L
    }
}
