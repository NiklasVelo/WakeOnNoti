package io.github.niklasvelo.wakeonnoti.engine

/**
 * Whether a notification says anything new. Apps update a showing notification on every small
 * change (sorting, progress, read state, a fresh timestamp), so an update that says what its key
 * said last is no news.
 *
 * And the same words are news at most once in [window], whatever key they come under. The window
 * runs from the post that was news and nothing held back moves it: an app that keeps posting its
 * notification anew gets through once per window at the most, and posting often does not keep it
 * quiet any longer. It is measured by [NotiEvent.elapsed], so setting the phone's clock back does
 * not stretch it. What the window holds back is one of two kinds:
 *
 * - The same notification again: dismissed ([forget]) and back, under its old key or a new one, or
 *   changed and changed back (A, B, A). It only waits: its first post after the window is news
 *   (Niklas, AutoAI task #1430). Not by itself - Android has to hand it over again.
 * - A copy under another key of a notification that still shows (a phone and a watch copy): one
 *   event, so its unchanged updates stay no news for good.
 *
 * Calls are left out of this.
 *
 * Held in memory only: [CatchUp] keeps what has to outlive the process. No Android in here, so
 * tests reach it.
 */
class Dedupe(private val window: Long = 30_000L, private val max: Int = 500) {
    /** What a key said last. [waiting]: the window held it back, so its next post is judged again. */
    private class Said(val words: String, val waiting: Boolean = false)

    /** Words that were news: when ([NotiEvent.elapsed]), under which key, and whether that notification is [gone] since. */
    private class News(val at: Long, val key: String, var gone: Boolean = false)

    private val lastByKey = object : LinkedHashMap<String, Said>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Said>?) = size > max
    }
    private val recent = LinkedHashMap<String, News>()

    /** Known already: a re-post of one of these is not news, whether it was waiting before or not. */
    @Synchronized
    fun seed(events: List<NotiEvent>) {
        events.forEach { lastByKey[it.key] = Said(it.fingerprint) }
    }

    /**
     * Dismissed or cancelled: what the key said last is forgotten, so its next post counts like one
     * under a new key. The same words are news again (a re-alert) once [window] has passed since the
     * post that was news. Back sooner it stays quiet until then. A call is news at once.
     */
    @Synchronized
    fun forget(key: String) {
        lastByKey.remove(key)
        recent.values.forEach { if (it.key == key) it.gone = true }
    }

    /** Notes [e]; true when it is news. */
    @Synchronized
    fun isNew(e: NotiEvent): Boolean {
        val fp = e.fingerprint
        val before = lastByKey.put(e.key, Said(fp))
        if (before?.words == fp && !before.waiting) return false
        // a call is no copy of another one: someone calling twice in a row reads the same, all the
        // more when Android hides the number, and the first call's notification is gone by then
        if (e.isCall) return true
        recent.entries.removeAll { e.elapsed - it.value.at > window }
        val news = recent[fp]
        if (news != null) {
            // this key's own words, or those of a notification that is gone: not yet. Otherwise a
            // copy of one that still shows: not at all
            if (news.gone || news.key == e.key) lastByKey[e.key] = Said(fp, waiting = true)
            return false
        }
        // news: whatever else waits with these words is told by this one, or two copies that came
        // back together would each fire, one window apart
        lastByKey.entries.forEach { if (it.value.words == fp) it.setValue(Said(fp)) }
        recent[fp] = News(e.elapsed, e.key)
        return true
    }
}
