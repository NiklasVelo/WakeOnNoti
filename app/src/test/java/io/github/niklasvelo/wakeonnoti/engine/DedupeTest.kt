package io.github.niklasvelo.wakeonnoti.engine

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

    /*
     * The next two pin down what the code does today, found while writing these tests (task #1409):
     * the 30-second memory is meant for copies under another key, but it also holds the key's own
     * earlier words. forget() says the next post under a dismissed key is news; within 30 seconds of
     * the first it is not. Whoever changes that: change these with it.
     */

    @Test
    fun `today, within 30 seconds a dismissal does not make the same words news`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti()))
        d.forget("a")
        assertFalse(d.isNew(noti(at = t0 + 5 * sec)))
    }

    @Test
    fun `today, within 30 seconds a key going back to its earlier words is no news`() {
        val d = Dedupe()
        assertTrue(d.isNew(noti(text = "door open")))
        assertTrue(d.isNew(noti(text = "door closed", at = t0 + 5 * sec)))
        assertFalse(d.isNew(noti(text = "door open", at = t0 + 10 * sec)))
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
