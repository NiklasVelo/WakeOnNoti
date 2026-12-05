package io.github.niklasvelo.wakeonnoti.engine

/**
 * Whether a notification says anything new. Apps update a showing notification on every small
 * change (sorting, progress, read state, a fresh timestamp), so an update that says what its key
 * said last is no news.
 *
 * And until more than [window] has passed since words were news, the same words are no news again,
 * whatever key they come under: another one (a phone and a watch copy are one event) or the same
 * one - a notification dismissed and posted again ([forget]), or one that changes and changes back
 * (A, B, A). That is intended (Niklas, AutoAI task #1430: it stays that way). Calls are left out of
 * this.
 *
 * Held in memory only: [CatchUp] keeps what has to outlive the process. No Android in here, so
 * tests reach it.
 */
class Dedupe(private val window: Long = 30_000L, private val max: Int = 500) {
    private val lastByKey = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > max
    }
    private val recent = LinkedHashMap<String, Long>()

    /** Known already: a re-post of one of these is not news. */
    @Synchronized
    fun seed(events: List<NotiEvent>) {
        events.forEach { lastByKey[it.key] = it.fingerprint }
    }

    /**
     * Dismissed or cancelled: what the key said last is forgotten, so its next post counts like one
     * under a new key. The same words are news again (a re-alert) only more than [window] after the
     * post that was news. One that comes back sooner is no news, on purpose, and being known under
     * its key again, neither are its unchanged updates, however late. A call is news at once.
     */
    @Synchronized
    fun forget(key: String) {
        lastByKey.remove(key)
    }

    /** Notes [e]; true when it is news. */
    @Synchronized
    fun isNew(e: NotiEvent): Boolean {
        val fp = e.fingerprint
        if (lastByKey.put(e.key, fp) == fp) return false
        // a call is no copy of another one: someone calling twice in a row reads the same, all the
        // more when Android hides the number, and the first call's notification is gone by then
        if (e.isCall) return true
        // by the words alone, so this key's own earlier ones count too: intended, see above
        recent.entries.removeAll { e.time - it.value > window }
        if (recent.containsKey(fp)) return false
        recent[fp] = e.time
        return true
    }
}
