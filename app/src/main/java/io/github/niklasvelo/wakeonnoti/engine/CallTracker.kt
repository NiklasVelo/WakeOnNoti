package io.github.niklasvelo.wakeonnoti.engine

/**
 * What the rules did with each call, by the key of its notification. A call fires a rule once,
 * however often the phone app updates its notification: Google's Phone turns it "ongoing" when
 * answered, Samsung's is said to be updated many times during a call. And a call that rang and is
 * now answered says so once. A removed notification is forgotten, so the next call under the same
 * key is a new one. No Android in here, so tests reach it.
 */
class CallTracker(private val max: Int = 100) {
    /** Call key -> ids of the rules that fired for it. */
    private val fired = object : LinkedHashMap<String, MutableSet<String>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?) = size > max
    }

    /** Keys of calls seen ringing and not answered since. */
    private val rang = LinkedHashSet<String>()

    /** Notes [e]; true when it is a call that was seen ringing and is now answered (or turned outgoing). */
    @Synchronized
    fun answered(e: NotiEvent): Boolean {
        if (!e.isCall || e.key.isEmpty()) return false
        if (e.ringing) {
            rang.remove(e.key)
            rang += e.key
            while (rang.size > max) rang.remove(rang.first())
            return false
        }
        return e.callConnected && rang.remove(e.key)
    }

    /** Whether [ruleId] fired for the call [e] belongs to already. Never for anything that is not a call. */
    @Synchronized
    fun firedBefore(ruleId: String, e: NotiEvent): Boolean =
        e.isCall && e.key.isNotEmpty() && fired[e.key]?.contains(ruleId) == true

    @Synchronized
    fun fired(ruleId: String, e: NotiEvent) {
        if (e.isCall && e.key.isNotEmpty()) fired.getOrPut(e.key) { mutableSetOf() } += ruleId
    }

    @Synchronized
    fun forget(key: String) {
        fired.remove(key)
        rang.remove(key)
    }
}
