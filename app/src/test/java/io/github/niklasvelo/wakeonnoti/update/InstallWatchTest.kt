package io.github.niklasvelo.wakeonnoti.update

import io.github.niklasvelo.wakeonnoti.update.InstallWatch.OnOpen
import io.github.niklasvelo.wakeonnoti.update.InstallWatch.Show
import io.github.niklasvelo.wakeonnoti.update.InstallWatch.Whose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An install handed to Android, followed until its result, or until the updater stops waiting. */
class InstallWatchTest {
    private val limit = InstallWatch.LIMIT_MS
    private val t0 = 1_000_000L
    private val watch = InstallWatch()

    @Test
    fun `the limit is ten minutes`() {
        assertEquals(10 * 60_000L, limit)
    }

    @Test
    fun `nothing installed, nothing to do`() {
        assertNull(watch.attempt)
        assertEquals(OnOpen.NONE, watch.onOpen(sessionAlive = true, now = t0))
        assertEquals(OnOpen.NONE, watch.onOpen(sessionAlive = false, now = t0))
        assertNull(watch.dueAt())
        assertNull(watch.expire(t0 + 99 * limit))
        assertNull(watch.giveUp())
        assertFalse(watch.asked(7, shown = false, now = t0))
        assertNull(watch.shown(7, t0))
        assertEquals(Whose.OTHER, watch.ended(7))
    }

    // ------------------------------------------------------- without a prompt --

    @Test
    fun `an install underway is left alone while its session lives`() {
        watch.started(7, t0)
        assertEquals(OnOpen.WAIT, watch.onOpen(sessionAlive = true, now = t0 + limit - 1))
        assertEquals(7, watch.attempt?.sessionId)
    }

    @Test
    fun `a session Android no longer has, with no result, is offered again when the app opens`() {
        watch.started(7, t0)
        assertEquals(OnOpen.GONE, watch.onOpen(sessionAlive = false, now = t0 + 1))
        assertNull(watch.attempt)
        assertNull(watch.dueAt())
        // and then there is nothing left to wait for
        assertEquals(OnOpen.NONE, watch.onOpen(sessionAlive = false, now = t0 + 2))
    }

    @Test
    fun `its result coming late is somebody else's, not one the updater abandoned`() {
        watch.started(7, t0)
        watch.onOpen(sessionAlive = false, now = t0 + 1)
        assertEquals(Whose.OTHER, watch.ended(7))
    }

    @Test
    fun `gone counts before the limit`() {
        watch.started(7, t0)
        assertEquals(OnOpen.GONE, watch.onOpen(sessionAlive = false, now = t0 + 5 * limit))
        // not abandoned by the updater: there was nothing left to abandon
        assertEquals(Whose.OTHER, watch.ended(7))
    }

    // --------------------------------------------------------------- the limit --

    @Test
    fun `the timer gives up at ten minutes after the commit, not before`() {
        watch.started(7, t0)
        assertEquals(t0 + limit, watch.dueAt())
        assertNull(watch.expire(t0 + limit - 1))
        assertEquals(7, watch.attempt?.sessionId)
        assertEquals(7, watch.expire(t0 + limit))
        assertNull(watch.attempt)
        assertNull(watch.dueAt())
        // once only
        assertNull(watch.expire(t0 + limit + 1))
    }

    @Test
    fun `opening the app past the limit gives up too, even with the session still there`() {
        watch.started(7, t0)
        assertEquals(OnOpen.TIMED_OUT, watch.onOpen(sessionAlive = true, now = t0 + limit))
        assertNull(watch.attempt)
        assertNull(watch.expire(t0 + 2 * limit))
    }

    @Test
    fun `the aborted result of a session given up on is the updater's own doing`() {
        watch.started(7, t0)
        watch.expire(t0 + limit)
        assertEquals(Whose.ABANDONED, watch.ended(7))
    }

    @Test
    fun `a shorter limit can be set`() {
        val quick = InstallWatch(limitMs = 1_000)
        quick.started(1, t0)
        assertNull(quick.expire(t0 + 999))
        assertEquals(1, quick.expire(t0 + 1_000))
    }

    // ------------------------------------------------------------ the prompt --

    @Test
    fun `a prompt Android asked for while the app was away goes up when it opens`() {
        watch.started(7, t0)
        assertTrue(watch.asked(7, shown = false, now = t0 + 1_000))
        assertEquals(OnOpen.SHOW_PROMPT, watch.onOpen(sessionAlive = true, now = t0 + 2_000))
        // the updater puts it up and says so: its first time, so it replaces a stale prompt;
        // the next opening leaves it
        assertEquals(Show.FIRST, watch.shown(7, t0 + 2_000))
        assertEquals(OnOpen.WAIT, watch.onOpen(sessionAlive = true, now = t0 + 3_000))
    }

    @Test
    fun `a prompt that went up at once is not put up again by opening the app`() {
        watch.started(7, t0)
        assertTrue(watch.asked(7, shown = true, now = t0 + 1_000))
        assertEquals(OnOpen.WAIT, watch.onOpen(sessionAlive = true, now = t0 + 2_000))
    }

    @Test
    fun `a prompt is first only once per session, and again for a new one`() {
        watch.started(7, t0)
        watch.asked(7, shown = true, now = t0 + 1)
        // went up at once when Android asked: from the app it is brought to the front again
        assertEquals(Show.AGAIN, watch.shown(7, t0 + 2))
        assertEquals(Show.AGAIN, watch.shown(7, t0 + 3))

        watch.ended(7)
        watch.started(8, t0 + 10)
        watch.asked(8, shown = false, now = t0 + 11)
        assertEquals(Show.FIRST, watch.shown(8, t0 + 12))
        assertEquals(Show.AGAIN, watch.shown(8, t0 + 13))
    }

    @Test
    fun `asking without the prompt on screen does not move the limit`() {
        watch.started(7, t0)
        watch.asked(7, shown = false, now = t0 + 60_000)
        assertEquals(t0 + limit, watch.dueAt())
        assertEquals(7, watch.expire(t0 + limit))
    }

    @Test
    fun `the prompt going on screen starts the ten minutes anew`() {
        watch.started(7, t0)
        watch.asked(7, shown = true, now = t0 + 60_000)
        assertEquals(t0 + 60_000 + limit, watch.dueAt())
        assertNull(watch.expire(t0 + limit))

        // put up again from the app at minute 9
        assertEquals(Show.AGAIN, watch.shown(7, t0 + 9 * 60_000))
        assertEquals(t0 + 9 * 60_000 + limit, watch.dueAt())
        assertNull(watch.expire(t0 + 60_000 + limit))
        assertEquals(OnOpen.WAIT, watch.onOpen(sessionAlive = true, now = t0 + 9 * 60_000 + limit - 1))
        assertEquals(7, watch.expire(t0 + 9 * 60_000 + limit))
    }

    @Test
    fun `past the limit the prompt is not put up any more`() {
        watch.started(7, t0)
        watch.asked(7, shown = false, now = t0 + 1_000)
        assertEquals(OnOpen.TIMED_OUT, watch.onOpen(sessionAlive = true, now = t0 + limit))
    }

    @Test
    fun `the prompt is put up only for the attempt, and only once Android asked`() {
        watch.started(7, t0)
        assertNull("Android has not asked yet", watch.shown(7, t0 + 1))
        assertFalse("another session", watch.asked(8, shown = true, now = t0 + 1))
        assertNull("another session", watch.shown(8, t0 + 1))
        val a = watch.attempt!!
        assertFalse(a.asked)
        assertEquals(t0, a.since)
    }

    @Test
    fun `a prompt for a session given up on is not shown`() {
        watch.started(7, t0)
        watch.expire(t0 + limit)
        assertFalse(watch.asked(7, shown = false, now = t0 + limit + 1))
        assertNull(watch.attempt)
    }

    // ------------------------------------------------------------- results --

    @Test
    fun `the attempt's result ends it`() {
        watch.started(7, t0)
        watch.asked(7, shown = true, now = t0 + 1)
        assertEquals(Whose.CURRENT, watch.ended(7))
        assertNull(watch.attempt)
        assertNull(watch.dueAt())
        assertEquals(OnOpen.NONE, watch.onOpen(sessionAlive = false, now = t0 + 2))
        // a second result for it is nobody's any more
        assertEquals(Whose.OTHER, watch.ended(7))
    }

    @Test
    fun `another session's result leaves the attempt alone`() {
        watch.started(7, t0)
        assertEquals(Whose.OTHER, watch.ended(3))
        assertEquals(7, watch.attempt?.sessionId)
    }

    @Test
    fun `leftovers abandoned before a new attempt report as abandoned, the new one as current`() {
        watch.abandoning(3)
        watch.abandoning(4)
        watch.started(7, t0)
        assertEquals(Whose.ABANDONED, watch.ended(4))
        assertEquals(Whose.ABANDONED, watch.ended(3))
        assertEquals(7, watch.attempt?.sessionId)
        assertEquals(Whose.CURRENT, watch.ended(7))
    }

    @Test
    fun `abandoning the attempt's own session gives it up`() {
        watch.started(7, t0)
        watch.abandoning(7)
        assertNull(watch.attempt)
        assertEquals(Whose.ABANDONED, watch.ended(7))
    }

    @Test
    fun `a new attempt gives up the one before`() {
        watch.started(7, t0)
        watch.started(8, t0 + 5)
        assertEquals(8, watch.attempt?.sessionId)
        assertEquals(t0 + 5, watch.attempt?.since)
        assertEquals(Whose.ABANDONED, watch.ended(7))
        assertEquals(Whose.CURRENT, watch.ended(8))
    }

    @Test
    fun `given up by the app's own failure, its session counts as abandoned`() {
        watch.started(7, t0)
        assertEquals(7, watch.giveUp())
        assertNull(watch.giveUp())
        assertEquals(Whose.ABANDONED, watch.ended(7))
    }

    @Test
    fun `it remembers the last 64 sessions it abandoned`() {
        for (id in 1..70) watch.abandoning(id)
        for (id in 1..6) assertEquals("$id", Whose.OTHER, watch.ended(id))
        for (id in 7..70) assertEquals("$id", Whose.ABANDONED, watch.ended(id))
        // abandoning one again makes it the newest, not a second entry
        watch.abandoning(7)
        for (id in 71..133) watch.abandoning(id)
        assertEquals(Whose.ABANDONED, watch.ended(7))
        assertEquals(Whose.OTHER, watch.ended(8))
    }
}
