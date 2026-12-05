package io.github.niklasvelo.wakeonnoti.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The times every notification moves are written at most once a minute (AutoAI task #1420). */
class StampsTest {
    private class MapState : Stamps.State {
        val longs = HashMap<String, Long>()
        var writes = 0
        override fun getLong(key: String) = longs[key]
        override fun putLongs(values: Map<String, Long>) {
            longs.putAll(values)
            writes++
        }
    }

    private val t0 = 1_800_000_000_000L
    private val sec = 1_000L
    private val state = MapState()
    private val stamps = Stamps(state)

    /** As NotiListener does it for a notification that counts. */
    private fun post(at: Long) {
        stamps.hold("noti", at)
        stamps.set("live", at)
    }

    @Test
    fun `the first time is written at once`() {
        post(t0)
        assertEquals(mapOf("noti" to t0, "live" to t0), state.longs)
        assertEquals(1, state.writes)
    }

    @Test
    fun `a post every second is one write a minute, for both times`() {
        for (s in 0 until 300) post(t0 + s * sec)
        assertEquals(5, state.writes)
        assertEquals(mapOf("noti" to t0 + 240 * sec, "live" to t0 + 240 * sec), state.longs)
    }

    @Test
    fun `due at 60 seconds, not a millisecond sooner`() {
        post(t0)
        post(t0 + 60 * sec - 1)
        assertEquals(1, state.writes)
        post(t0 + 60 * sec)
        assertEquals(2, state.writes)
        assertEquals(t0 + 60 * sec, state.longs["live"])
    }

    @Test
    fun `what is stored stays less than a minute behind and is never ahead, whatever comes when`() {
        val random = java.util.Random(1420)
        var now = t0
        val latest = HashMap<String, Long>()
        repeat(5_000) {
            now += random.nextInt(if (random.nextInt(20) == 0) 600_000 else 5_000)
            // a post, or only a removal or the doctor's check
            if (random.nextBoolean()) {
                post(now)
                latest["noti"] = now
            } else {
                stamps.set("live", now)
            }
            latest["live"] = now
            latest.forEach { (key, time) ->
                val behind = time - state.longs.getValue(key)
                assertTrue("$key $behind", behind in 0 until 60 * sec)
            }
        }
    }

    @Test
    fun `the running process reads the newest time, a restarted one what was written`() {
        post(t0)
        post(t0 + 30 * sec)
        assertEquals(t0 + 30 * sec, stamps.get("noti"))
        assertEquals(t0 + 30 * sec, stamps.get("live"))
        val restarted = Stamps(state)
        assertEquals(t0, restarted.get("noti"))
        assertEquals(t0, restarted.get("live"))
        assertNull(restarted.get("other"))
    }

    @Test
    fun `a time only held goes out with the next write, not by itself`() {
        stamps.set("live", t0)
        stamps.hold("noti", t0 + sec)
        assertEquals(1, state.writes)
        assertNull(state.longs["noti"])
        assertEquals(t0 + sec, stamps.get("noti"))
        stamps.set("live", t0 + 2 * sec, flush = true)
        assertEquals(t0 + sec, state.longs["noti"])
    }

    @Test
    fun `a held time that is due is written, however fresh the other one is`() {
        post(t0)
        stamps.set("live", t0 + 600 * sec)  // a removal after a quiet while
        post(t0 + 605 * sec)
        assertEquals(t0 + 605 * sec, state.longs["noti"])
        assertEquals(3, state.writes)
    }

    @Test
    fun `flush writes at once, and nothing that is stored already`() {
        post(t0)
        stamps.set("live", t0 + sec, flush = true)
        assertEquals(t0 + sec, state.longs["live"])
        assertEquals(2, state.writes)
        stamps.set("live", t0 + sec, flush = true)
        assertEquals(2, state.writes)
    }

    @Test
    fun `a clock set back is written at once, or the stored time would stay ahead`() {
        post(t0)
        post(t0 - 3600 * sec)
        assertEquals(t0 - 3600 * sec, state.longs["live"])
        assertEquals(t0 - 3600 * sec, state.longs["noti"])
    }

    @Test
    fun `values set together are stored together, never one without the others (task #1434)`() {
        val up = 5_000_000L
        stamps.set(mapOf("live" to t0, "up" to up, "boot" to 7L))
        assertEquals(1, state.writes)
        stamps.set(mapOf("live" to t0 + 30 * sec, "up" to up + 30 * sec, "boot" to 7L))
        assertEquals(1, state.writes)
        assertEquals(mapOf("live" to t0, "up" to up, "boot" to 7L), state.longs)
        // the wall clock set back a day: due, and all of them go
        stamps.set(mapOf("live" to t0 + 40 * sec - 86_400 * sec, "up" to up + 40 * sec, "boot" to 7L))
        assertEquals(mapOf("live" to t0 + 40 * sec - 86_400 * sec, "up" to up + 40 * sec, "boot" to 7L), state.longs)
        // a reboot: the clock since boot starts again, also due
        val restarted = Stamps(state)
        restarted.set(mapOf("live" to t0 + 50 * sec - 86_400 * sec, "up" to 20 * sec, "boot" to 8L))
        assertEquals(mapOf("live" to t0 + 50 * sec - 86_400 * sec, "up" to 20 * sec, "boot" to 8L), state.longs)
        assertEquals(3, state.writes)
    }

    @Test
    fun `a restarted process does not write within the minute of the last write`() {
        stamps.set("live", t0)
        val restarted = Stamps(state)
        restarted.set("live", t0 + 59 * sec)
        assertEquals(1, state.writes)
        restarted.set("live", t0 + 61 * sec)
        assertEquals(2, state.writes)
    }
}
