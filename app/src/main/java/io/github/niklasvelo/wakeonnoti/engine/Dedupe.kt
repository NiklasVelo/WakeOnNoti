package io.github.niklasvelo.wakeonnoti.engine

/**
 * Whether a notification says anything new. Apps update a showing notification on every small
 * change (sorting, progress, read state, a fresh timestamp); only a change in what it says is news.
 * And the same words under another key within [window] are one event (a phone and a watch copy).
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

    /** Dismissed or cancelled: the next post under this key is news even if it reads the same (a re-alert). */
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
        recent.entries.removeAll { e.time - it.value > window }
        if (recent.containsKey(fp)) return false
        recent[fp] = e.time
        return true
    }
}
