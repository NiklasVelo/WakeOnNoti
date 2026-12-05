package io.github.niklasvelo.wakeonnoti.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * log.json is written in batches, and no entry waits longer than it may (AutoAI task #1432): a
 * notification entry at most a minute, any other entry 3 s, nothing at all after a flush.
 */
class LogWritesTest {
    private val sec = 1_000L

    /** A single thread that runs what is due in order, as EventLog's executor does, by a clock of its own. */
    private class Task(val at: Long, val seq: Int, val run: () -> Unit)

    private var clock = 0L
    private var seq = 0
    private val queue = mutableListOf<Task>()

    /** Entries added, in order: the time and kind of each. */
    private val entries = mutableListOf<Pair<Long, LogKind>>()

    /** Each write: when it started, and how many entries it took (all those added before it). */
    private val writes = mutableListOf<Pair<Long, Int>>()

    /** Runs inside a write, after it took its entries: another thread adding meanwhile. */
    private var duringWrite: (() -> Unit)? = null

    private val log = LogWrites(
        now = { clock },
        schedule = { delay, run -> queue += Task(clock + delay, seq++, run) },
        write = {
            writes += clock to entries.size
            duringWrite?.also { duringWrite = null }?.invoke()
        },
    )

    private fun add(kind: LogKind = LogKind.NOTIFICATION) {
        entries += clock to kind
        log.added(kind)
    }

    private fun advanceTo(t: Long) {
        while (true) {
            val next = queue.filter { it.at <= t }.minWithOrNull(compareBy({ it.at }, { it.seq })) ?: break
            queue.remove(next)
            clock = maxOf(clock, next.at)
            next.run()
        }
        clock = t
    }

    private fun times() = writes.map { it.first }

    /** When each entry was written: the first write that took it, or null. */
    private fun writtenAt(): List<Long?> = entries.indices.map { i -> writes.firstOrNull { it.second > i }?.first }

    @Test
    fun `a single notification is written within 3 s, as before`() {
        add()
        advanceTo(3 * sec - 1)
        assertEquals(emptyList<Long>(), times())
        advanceTo(3 * sec)
        assertEquals(listOf(3 * sec to 1), writes)
    }

    @Test
    fun `a burst is one write`() {
        repeat(50) { advanceTo(it * 10L); add() }
        add(LogKind.FIRED)
        add(LogKind.INFO)
        advanceTo(10 * sec)
        assertEquals(listOf(3 * sec to 52), writes)
    }

    @Test
    fun `a notification every 3 s is one write a minute, and each waits a minute at most`() {
        for (s in 0 until 600 step 3) {
            advanceTo(s * sec)
            add()
        }
        advanceTo(700 * sec)
        // before: a write every 3 s, 200 of them
        assertEquals(11, writes.size)
        times().zipWithNext().forEach { (a, b) -> assertTrue("$a -> $b", b - a >= 60 * sec) }
        writtenAt().forEachIndexed { i, at ->
            assertTrue("entry $i", at != null && at - entries[i].first <= 60 * sec)
        }
    }

    @Test
    fun `a notification after a quiet minute is written within 3 s again`() {
        add()
        advanceTo(10 * sec)
        add()  // a minute after the last write: at 63 s
        advanceTo(100 * sec)
        add()  // the last write was at 63 s: 37 s ago, so it waits until 123 s
        advanceTo(122 * sec)
        add()
        advanceTo(200 * sec)
        add()  // 77 s after the last write
        advanceTo(300 * sec)
        assertEquals(listOf(3 * sec, 63 * sec, 123 * sec, 203 * sec), times())
        assertEquals(listOf(1, 2, 4, 5), writes.map { it.second })
    }

    @Test
    fun `any other entry is written within 3 s and takes the waiting notifications along`() {
        for (kind in listOf(LogKind.FIRED, LogKind.INFO, LogKind.ERROR)) {
            writes.clear()
            val t = clock
            add()
            advanceTo(t + 10 * sec)  // written at +3 s
            add()
            add()  // these two wait for +63 s
            advanceTo(t + 20 * sec)
            add(kind)
            advanceTo(t + 200 * sec)
            // the write that was due at +63 s went with it and does not write again
            assertEquals(listOf(t + 3 * sec, t + 23 * sec), times())
            assertEquals(entries.size, writes.last().second)
        }
    }

    @Test
    fun `flush writes what waits at once`() {
        add()
        advanceTo(5 * sec)
        add()
        advanceTo(20 * sec)
        log.flush()
        advanceTo(20 * sec)
        assertEquals(listOf(3 * sec to 1, 20 * sec to 2), writes)
        advanceTo(200 * sec)
        assertEquals("the write that was due at 63 s writes nothing again", 2, writes.size)
    }

    @Test
    fun `flush writes also what is due within 3 s, at once`() {
        add(LogKind.ERROR)
        advanceTo(1 * sec)
        log.flush()
        advanceTo(1 * sec)
        assertEquals(listOf(1 * sec to 1), writes)
        advanceTo(10 * sec)
        assertEquals(1, writes.size)
    }

    @Test
    fun `flush with nothing waiting writes nothing`() {
        log.flush()
        add()
        advanceTo(5 * sec)
        log.flush()
        log.flush()
        advanceTo(100 * sec)
        assertEquals(listOf(3 * sec to 1), writes)
    }

    @Test
    fun `a flush counts as a write for the next minute`() {
        add()
        advanceTo(1 * sec)
        log.flush()
        advanceTo(30 * sec)
        add()
        advanceTo(200 * sec)
        assertEquals(listOf(1 * sec, 61 * sec), times())
    }

    @Test
    fun `clearing writes at once, also with nothing waiting`() {
        log.changed()
        advanceTo(0)
        assertEquals(listOf(0L to 0), writes)
        advanceTo(10 * sec)
        add()
        add()
        advanceTo(11 * sec)
        log.changed()
        advanceTo(11 * sec)
        assertEquals(listOf(0L to 0, 11 * sec to 2), writes)
        advanceTo(200 * sec)
        assertEquals(2, writes.size)
    }

    @Test
    fun `an entry added while a write runs is not lost`() {
        add()
        duringWrite = { add(LogKind.ERROR) }
        advanceTo(3 * sec)
        assertEquals(listOf(3 * sec to 1), writes)
        advanceTo(6 * sec)
        assertEquals(listOf(3 * sec to 1, 6 * sec to 2), writes)

        duringWrite = { add() }
        add(LogKind.INFO)
        advanceTo(200 * sec)
        // the notification came during the write at 9 s: it waits a minute from that write
        assertEquals(listOf(3 * sec, 6 * sec, 9 * sec, 69 * sec), times())
        assertEquals(entries.size, writes.last().second)
    }

    @Test
    fun `whatever comes when, no entry waits longer than it may, and notifications alone write once a minute`() {
        val random = java.util.Random(1432)
        val flushes = mutableListOf<Pair<Long, Int>>()  // when, and how many entries had come by then
        repeat(5_000) {
            advanceTo(clock + random.nextInt(8_000))
            when (random.nextInt(40)) {
                0 -> { log.flush(); flushes += clock to entries.size }
                in 1..4 -> add(LogKind.entries[1 + random.nextInt(3)])
                else -> add()
            }
        }
        val end = clock
        advanceTo(end + 61 * sec)
        val writtenAt = writtenAt()
        // a flush: whatever came before it is written by then
        flushes.forEach { (f, came) ->
            (0 until came).forEach { i -> assertTrue("flush at $f, entry $i", writtenAt[i]!! <= f) }
        }
        writtenAt.forEachIndexed { i, at ->
            val (t, kind) = entries[i]
            val limit = if (kind == LogKind.NOTIFICATION) 60 * sec else 3 * sec
            assertTrue("$kind at $t: written at $at", at != null && at - t in 0..limit)
        }
        // sooner than a minute after the last write only for something that may not wait
        val soon = entries.filter { it.second != LogKind.NOTIFICATION }.map { it.first } + flushes.map { it.first }
        times().zipWithNext().forEach { (a, b) ->
            assertTrue("$a -> $b", b - a >= 60 * sec || soon.any { it in a..b })
        }
        assertTrue("writes: ${writes.size}", writes.size < entries.size / 3)
    }
}
