package io.github.niklasvelo.wakeonnoti.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a notification is news: by its key and what it says, and across keys for 30 seconds. */
class DedupeTest {
    private val t0 = 1_800_000_000_000L
    private val sec = 1_000L

    private fun noti(
        key: String = "a",
        text: String = "wake up",
        at: Long = t0,
        title: String = "Anna",
        pkg: String = "org.example.chat",
        stamp: Long = 0,
        category: String = "",
    ) = NotiEvent(pkg = pkg, appName = "Chat", title = title, text = text, key = key, stamp = stamp, category = category, time = at)

    @Test
    fun `the first post is news, an unchanged update of it is not, however much later`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        assertFalse(d.isNew(noti(at = t0 + sec)))
        assertFalse(d.isNew(noti(at = t0 + 10 * 3600 * sec)))
    }

    @Test
    fun `a changed title or text is news`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        assertTrue(d.isNew(noti(text = "wake up!", at = t0 + sec)))
        assertTrue(d.isNew(noti(text = "wake up!", title = "Anna (2)", at = t0 + 2 * sec)))
    }

    @Test
    fun `what only changes how it shows is no news`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        val update = noti(at = t0 + 60 * sec).copy(
            ongoing = true, foregroundService = true, channel = "other", appName = "Chat 2", people = listOf(NotiPerson("Anna")),
        )
        assertFalse(d.isNew(update))
    }

    @Test
    fun `the same words of a chat sent again are told apart by their message time`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti(stamp = 1)))
        assertFalse(d.isNew(noti(stamp = 1, at = t0 + sec)))
        assertTrue(d.isNew(noti(stamp = 2, at = t0 + 2 * sec)))
    }

    // ----------------------------------------------------------- across keys --

    @Test
    fun `the same words under another key are one event for 30 seconds, then news again`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti("phone")))
        assertFalse(d.isNew(noti("watch", at = t0 + 30 * sec)))
        assertTrue(d.isNew(noti("tablet", at = t0 + 30 * sec + 1)))
    }

    @Test
    fun `the 30 seconds count from the first, copies do not stretch them`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti("a")))
        assertFalse(d.isNew(noti("b", at = t0 + 20 * sec)))
        assertTrue(d.isNew(noti("c", at = t0 + 31 * sec)))
    }

    @Test
    fun `other words, or the same words from another app, are another event`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti("a")))
        assertTrue(d.isNew(noti("b", text = "get up", at = t0 + sec)))
        assertTrue(d.isNew(noti("c", pkg = "org.example.mail", at = t0 + sec)))
    }

    @Test
    fun `a call is no copy of another call, but its own updates are no news`() {
        val d = Dedupe()
        val first = noti("call-1", text = "Incoming call", category = NotiEvent.CATEGORY_CALL)
        assertTrue(d.isNew(first))
        assertFalse(d.isNew(first.copy(time = t0 + sec)))
        assertTrue(d.isNew(first.copy(key = "call-2", time = t0 + 2 * sec)))
    }

    // ------------------------------------------------------- forget and seed --

    @Test
    fun `after a dismissal the same words are news again`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        assertTrue(d.isNew(noti(at = t0 + 31 * sec)))
    }

    @Test
    fun `a call posted again after it was removed is news at once`() {
        val d = Dedupe()
        val call = noti(text = "Incoming call", category = NotiEvent.CATEGORY_CALL)
        assertTrue(d.isNew(call))
        d.forget(call.key)
        assertTrue(d.isNew(call.copy(time = t0 + sec)))
    }

    // ------------------------------------------- held back, and for how long --

    /*
     * The 30-second memory goes by the words alone, so it holds a key's own earlier ones too, not
     * only copies under another key: a notification dismissed and back at once, or changed and
     * changed back, is no news (found in task #1409). For the 30 seconds and no longer: its first
     * post after them is news (Niklas, task #1430). A copy of one that still shows stays quiet.
     */

    @Test
    fun `within 30 seconds a dismissal does not make the same words news`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        assertFalse(d.isNew(noti(at = t0 + 5 * sec)))
    }

    @Test
    fun `dismissed and back at once, its first post after the 30 seconds is news, and only that one`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        assertFalse(d.isNew(noti(at = t0 + 5 * sec)))
        assertFalse(d.isNew(noti(at = t0 + 30 * sec)))
        assertTrue(d.isNew(noti(at = t0 + 30 * sec + 1)))
        assertFalse(d.isNew(noti(at = t0 + 31 * sec)))
        assertFalse(d.isNew(noti(at = t0 + 10 * 3600 * sec)))
    }

    @Test
    fun `that first post may come hours later`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        assertFalse(d.isNew(noti(at = t0 + 5 * sec)))
        assertTrue(d.isNew(noti(at = t0 + 10 * 3600 * sec)))
    }

    @Test
    fun `updates every few seconds after a dismissal do not stretch the wait, and get through once`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        val news = (1L..120L).map { it * 5 }.filter { d.isNew(noti(at = t0 + it * sec)) }
        assertEquals(listOf(35L), news)
    }

    @Test
    fun `an app removing and posting again every few seconds gets through once per 30 seconds`() {
        val d = Dedupe()
        val news = (0L..30L).map { it * 5 }.filter {
            d.forget("a")
            d.isNew(noti(at = t0 + it * sec))
        }
        assertEquals(listOf(0L, 35L, 70L, 105L, 140L), news)
    }

    @Test
    fun `so does one that takes a new key each time`() {
        val d = Dedupe()
        val news = (0L..30L).map { it * 5 }.filter {
            d.forget("key-${it - 5}")
            d.isNew(noti("key-$it", at = t0 + it * sec))
        }
        assertEquals(listOf(0L, 35L, 70L, 105L, 140L), news)
    }

    @Test
    fun `back under a new key once the old one is gone, it only waits as well`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti("1")))
        d.forget("1")
        assertFalse(d.isNew(noti("2", at = t0 + 5 * sec)))
        assertTrue(d.isNew(noti("2", at = t0 + 31 * sec)))
        assertFalse(d.isNew(noti("2", at = t0 + 90 * sec)))
    }

    @Test
    fun `within 30 seconds a key going back to its earlier words is no news`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti(text = "door open")))
        assertTrue(d.isNew(noti(text = "door closed", at = t0 + 5 * sec)))
        assertFalse(d.isNew(noti(text = "door open", at = t0 + 10 * sec)))
    }

    @Test
    fun `the earlier words it went back to are news again 30 seconds after they last were`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti(text = "door open")))
        assertTrue(d.isNew(noti(text = "door closed", at = t0 + 5 * sec)))
        assertFalse(d.isNew(noti(text = "door open", at = t0 + 10 * sec)))
        assertFalse(d.isNew(noti(text = "door open", at = t0 + 30 * sec)))
        assertTrue(d.isNew(noti(text = "door open", at = t0 + 31 * sec)))
        assertFalse(d.isNew(noti(text = "door open", at = t0 + 90 * sec)))
    }

    @Test
    fun `a copy of a notification that still shows stays quiet in all its updates`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti("phone")))
        assertFalse(d.isNew(noti("watch", at = t0 + sec)))
        assertFalse(d.isNew(noti("watch", at = t0 + 31 * sec)))
        // also once the first is dismissed: the copy was never news of its own
        d.forget("phone")
        assertFalse(d.isNew(noti("watch", at = t0 + 3600 * sec)))
    }

    @Test
    fun `two copies that come back at once after a dismissal get through once between them`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti("phone")))
        assertFalse(d.isNew(noti("watch", at = t0 + sec)))
        d.forget("phone")
        d.forget("watch")
        assertFalse(d.isNew(noti("phone", at = t0 + 5 * sec)))
        assertFalse(d.isNew(noti("watch", at = t0 + 6 * sec)))
        assertTrue(d.isNew(noti("phone", at = t0 + 31 * sec)))
        // the watch's next update only comes a window later: it was told with the phone's all the same
        assertFalse(d.isNew(noti("watch", at = t0 + 90 * sec)))
    }

    @Test
    fun `the 30 seconds are measured by the clock since boot, whatever the wall clock was set to`() {
        val d = Dedupe()
        fun posted(wall: Long, up: Long, key: String = "a") = noti(key, at = wall).copy(elapsed = up)
        assertTrue(d.isNew(posted(t0, 100 * sec)))
        d.forget("a")
        // set back an hour in between: by the wall clock the 30 seconds would only end in an hour
        val back = t0 - 3600 * sec
        assertFalse(d.isNew(posted(back, 130 * sec)))
        assertTrue(d.isNew(posted(back + 1, 130 * sec + 1)))
        // nor does a clock set forward cut them short, under another key either
        assertFalse(d.isNew(posted(t0 + 3600 * sec, 131 * sec, key = "b")))
    }

    // ------------------------------------------------------------------ seed --

    @Test
    fun `what a reconnect seeds is known, one that was waiting too`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        assertFalse(d.isNew(noti(at = t0 + 5 * sec)))
        d.seed(listOf(noti(at = t0 + 5 * sec)))
        assertFalse(d.isNew(noti(at = t0 + 90 * sec)))
    }

    @Test
    fun `what was seeded is known under its key, and is no event for other keys`() {
        val d = Dedupe()
        d.seed(listOf(noti("a"), noti("b", text = "hello")))
        assertFalse(d.isNew(noti("a", at = t0 + sec)))
        assertFalse(d.isNew(noti("b", text = "hello", at = t0 + sec)))
        assertTrue(d.isNew(noti("c", at = t0 + 2 * sec)))
        assertTrue(d.isNew(noti("b", text = "changed", at = t0 + 2 * sec)))
    }

    @Test
    fun `only so many keys are remembered, the first goes first`() {
        val d = Dedupe(max = 2)
        assertTrue(d.isNew(noti("1", text = "one")))
        assertTrue(d.isNew(noti("2", text = "two")))
        assertTrue(d.isNew(noti("3", text = "three")))
        val later = t0 + 60 * sec  // past the 30 seconds across keys
        assertFalse(d.isNew(noti("3", text = "three", at = later)))
        assertFalse(d.isNew(noti("2", text = "two", at = later)))
        assertTrue(d.isNew(noti("1", text = "one", at = later)))
    }
}
