package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Moment
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue's pauses and its 24 hours by both clocks (AutoAI task #1437). By the wall clock alone,
 * a clock set back a day held every waiting webhook for a day, and one set forward dropped them as
 * too old.
 */
class WebhookClockTest {
    private val sec = 1_000L
    private val min = 60 * sec
    private val hour = 60 * min
    private val day = 24 * hour
    private val t0 = 1_764_900_000_000L  // 2025-12-05T02:00:00Z
    /** The clock since boot at [t0]. */
    private val e0 = 5 * hour
    private val server = "https://hooks.example"

    /** [ms] after [t0], by both clocks, in boot 7. */
    private fun at(ms: Long) = Moment(t0 + ms, e0 + ms, 7)
    /** The same, with the wall clock set back a day. */
    private fun back(ms: Long) = at(ms).copy(time = t0 - day + ms)
    /** The same, with the wall clock set forward a day. */
    private fun ahead(ms: Long) = at(ms).copy(time = t0 + day + ms)

    private fun call(id: String, created: Moment, url: String = "$server/$id") =
        PendingCall(id, "Rule $id", url, "POST", emptyList(), "body", created = created)

    private fun Outbox.sendNext(now: Moment, attempt: Attempt): Outbox.Outcome {
        val next = next(now) ?: throw AssertionError("nothing due at $now")
        return record(next, attempt, now)
    }

    @Test
    fun `a clock set back a day holds no retry and no server pause`() {
        val box = Outbox(listOf(call("a", at(0)), call("b", at(1))))
        box.sendNext(at(0), Attempt.answer(503))  // 5 s for the call and its server

        // by the wall clock nothing would be due for a day
        assertNull(box.next(back(4_999)))
        assertEquals(1L, box.untilNext(back(4_999)))
        assertEquals("a", box.next(back(5_000))?.id)

        box.sendNext(back(5_000), Attempt.answer(429, "60"))
        assertEquals(60_000L, box.pauseLeft(server, back(5_000)))
        assertNull(box.next(back(64_999)))
        assertEquals("a", box.next(back(65_000))?.id)
    }

    @Test
    fun `a clock set back a day keeps the 24 hours`() {
        val box = Outbox(listOf(call("a", at(0))))

        assertTrue(box.expire(back(24 * hour - 1)).isEmpty())
        // the wall clock says it was queued just now
        assertEquals(listOf("a"), box.expire(back(24 * hour)).map { it.call.id })
    }

    @Test
    fun `a clock set forward a day drops nothing early and ends no pause early`() {
        val box = Outbox(listOf(call("a", at(0))))
        box.sendNext(at(0), Attempt.answer(503))

        assertTrue(box.expire(ahead(10 * sec)).isEmpty())
        assertNull(box.next(ahead(4_999)))
        assertEquals("a", box.next(ahead(5_000))?.id)
        assertTrue(box.add(call("b", ahead(hour)), ahead(hour)).isEmpty())
        // the oldest still goes first
        assertEquals(listOf("a", "b"), box.calls.map { it.id })
        assertEquals(listOf("a"), box.expire(ahead(24 * hour)).map { it.call.id })
    }

    @Test
    fun `after a reboot the wall clock tells, but a pause is over that long after the boot at the latest`() {
        val box = Outbox(listOf(call("a", at(0))))
        box.sendNext(at(0), Attempt.answer(503, "600"))

        // off for a minute, up for one
        assertEquals(8 * min, box.untilNext(Moment(t0 + 2 * min, min, 8)))
        // the clock set back a day across the reboot: 10 minutes from the boot
        assertEquals(9 * min, box.untilNext(Moment(t0 - day, min, 8)))
        assertEquals("a", box.next(Moment(t0 - day + 9 * min, 10 * min, 8))?.id)
    }

    @Test
    fun `after a reboot the 24 hours go by the wall clock, and by the time since the boot at the latest`() {
        val box = Outbox(listOf(call("a", at(0))))

        assertTrue(box.expire(Moment(t0 + 23 * hour, hour, 8)).isEmpty())
        assertEquals(1, box.expire(Moment(t0 + 24 * hour, hour, 8)).size)

        val setBack = Outbox(listOf(call("a", at(0))))
        assertTrue(setBack.expire(Moment(t0 - day + 23 * hour, 23 * hour, 8)).isEmpty())
        assertEquals(1, setBack.expire(Moment(t0 - day + 24 * hour, 24 * hour, 8)).size)
    }

    @Test
    fun `a reboot without a boot count shows while the phone has been up for less than back then`() {
        val box = Outbox(listOf(call("a", Moment(t0, e0, -1))))
        box.sendNext(Moment(t0, e0, -1), Attempt.answer(503, "600"))

        assertEquals(8 * min, box.untilNext(Moment(t0 + 2 * min, min, -1)))
        assertEquals(9 * min, box.untilNext(Moment(t0 - day, min, -1)))
        assertEquals(1, Outbox(box.calls).expire(Moment(t0 + 24 * hour, 4 * hour, -1)).size)
        assertTrue(Outbox(box.calls).expire(Moment(t0 - day + 4 * hour, 4 * hour, -1)).isEmpty())
    }

    @Test
    fun `its times put on today's clocks, a clock put right before a reboot does not count`() {
        // queued while the clock was a day behind, then put right
        val box = Outbox(listOf(call("a", back(0))))
        val notRebased = Outbox(listOf(call("a", back(0))))
        box.sendNext(back(0), Attempt.answer(503, "600"))
        notRebased.sendNext(back(0), Attempt.answer(503, "600"))

        assertTrue(box.rebase(at(hour)))
        // nothing moved since, or by the clocks' drift alone: nothing to write
        assertFalse(box.rebase(at(hour + 30 * min)))
        assertFalse(box.rebase(at(2 * hour).copy(time = t0 + 2 * hour + 500)))

        // a reboot an hour later
        val rebooted = Moment(t0 + 2 * hour + min, min, 8)
        assertTrue(box.expire(rebooted).isEmpty())
        assertEquals(1, notRebased.expire(rebooted).size)
        assertTrue(box.rebase(rebooted))
        assertEquals(8, box.calls.single().created.boot)
        // in this boot now: a clock set forward a day drops nothing
        assertTrue(box.expire(Moment(t0 + day + 3 * hour, hour, 8)).isEmpty())
        assertEquals(0L, box.untilNext(Moment(t0 + day + 3 * hour, hour, 8)))
    }

    @Test
    fun `the server's pause is put on today's clocks too`() {
        val box = Outbox(listOf(call("a", at(0))))
        box.sendNext(at(0), Attempt.answer(429, "3600"))

        box.rebase(back(10 * min))
        val written = box.toJson()
        val read = Outbox.fromJson(JSONObject(written.toString()), back(10 * min))
        assertEquals(t0 - day, read.calls.single().created.time)
        assertEquals(50 * min, read.pauseLeft(server, back(10 * min)))
        // a reboot 5 minutes later, by the clock as it is now
        assertEquals(45 * min, read.pauseLeft(server, Moment(t0 - day + 15 * min, min, 8)))
    }

    @Test
    fun `a Retry-After date counts from the answer's Date, not from the phone's clock`() {
        val asked = "Fri, 05 Dec 2025 02:01:00 GMT"
        val box = Outbox(listOf(call("a", back(0))))

        val behind = box.sendNext(back(0), Attempt.answer(503, asked, date = "Fri, 05 Dec 2025 02:00:00 GMT"))

        assertEquals(60_000L, (behind as Outbox.Outcome.Retrying).delay)
        assertEquals(60_000L, box.pauseLeft(server, back(0)))
        // without a Date, or one that does not read, the phone's clock
        assertEquals(60_000L, Delivery.retryAfter(Attempt.answer(503, asked), t0))
        assertEquals(30_000L, Delivery.retryAfter(Attempt.answer(503, asked, date = "yesterday"), t0 + 30_000))
        // seconds need no date
        assertEquals(120_000L, Delivery.retryAfter(Attempt.answer(503, "120", date = "Fri, 05 Dec 2025 02:00:00 GMT"), 0))
    }

    @Test
    fun `the queue's first form is read as of now, as long ago as the wall clock says`() {
        val json = JSONObject(
            """
            {"format": 1, "calls": [
              {"id": "new", "rule": "R", "url": "$server/new", "method": "POST", "created": ${t0 - sec}, "nextAt": ${t0 - sec}},
              {"id": "waiting", "rule": "R", "url": "$server/w", "method": "POST", "created": ${t0 - 3 * min},
               "attempts": 2, "nextAt": ${t0 + 7 * sec}, "last": "HTTP 503"},
              {"id": "old", "rule": "R", "url": "https://other.example/o", "method": "POST", "created": ${t0 - 25 * hour},
               "attempts": 40, "nextAt": ${t0 - min}, "last": "HTTP 503"}
            ], "paused": {"$server": ${t0 + 7 * sec}}}
            """,
        )

        val box = Outbox.fromJson(json, at(0))

        assertEquals(listOf("old", "waiting", "new"), box.calls.map { it.id })
        val waiting = box.calls[1]
        assertEquals(at(-3 * min), waiting.created)
        assertEquals(Wait(at(0), 7 * sec), waiting.wait)
        assertEquals(2, waiting.attempts)
        assertEquals("HTTP 503", waiting.last)
        assertEquals(0L, box.calls[2].wait.left(at(0)))
        assertEquals(7 * sec, box.pauseLeft(server, at(0)))
        // what the wall clock says is over 24 hours old goes, as it did
        assertEquals(listOf("old"), box.expire(at(0)).map { it.call.id })

        // from here on by both clocks: the clock set back a day holds nothing
        assertEquals("waiting", box.next(back(7 * sec))?.id)
        assertEquals(listOf("waiting", "new"), box.expire(back(24 * hour - sec)).map { it.call.id })

        // written in the new form, and read back as it is
        val again = Outbox.fromJson(json, at(0))
        val written = again.toJson()
        assertEquals(Outbox.FORMAT, written.getInt("format"))
        val read = Outbox.fromJson(JSONObject(written.toString()), at(hour))
        assertEquals(again.calls, read.calls)
        assertEquals(7 * sec, read.pauseLeft(server, at(0)))
    }

    @Test
    fun `the queue's first form does not hang on a clock set back since`() {
        // queued and paused while the clock read a day later than it does now
        val json = JSONObject(
            """
            {"format": 1, "calls": [
              {"id": "tried", "rule": "R", "url": "$server/t", "method": "POST", "created": ${t0 + day},
               "attempts": 3, "nextAt": ${t0 + day + 20 * sec}},
              {"id": "untried", "rule": "R", "url": "https://other.example/u", "method": "POST", "created": ${t0 + day},
               "nextAt": ${t0 + day}}
            ], "paused": {"$server": ${t0 + day + 20 * sec}}}
            """,
        )

        val box = Outbox.fromJson(json, at(0))

        // queued now, so the 24 hours start now
        assertTrue(box.calls.all { it.created == at(0) })
        // never tried: due at once; tried: no longer than the longest backoff
        assertEquals("untried", box.next(at(0))?.id)
        assertEquals(Delivery.MAX_RETRY_MS, box.pauseLeft(server, at(0)))
        assertEquals(Wait(at(0), Delivery.MAX_RETRY_MS), box.calls.first { it.id == "tried" }.wait)
        box.sendNext(at(0), Attempt.answer(200))
        assertEquals(Delivery.MAX_RETRY_MS, box.untilNext(at(0)))
        assertEquals("tried", box.next(at(Delivery.MAX_RETRY_MS))?.id)
        assertTrue(box.expire(at(24 * hour - 1)).isEmpty())
    }

    @Test
    fun `the queue's first form from before this boot`() {
        val json = JSONObject(
            """
            {"format": 1, "calls": [
              {"id": "a", "rule": "R", "url": "$server/a", "method": "POST", "created": ${t0 - 2 * hour}, "nextAt": ${t0 - 2 * hour}}
            ]}
            """,
        )

        // up for 10 minutes
        val counted = Outbox.fromJson(json, Moment(t0, 10 * min, 8)).calls.single().created
        assertEquals(Moment(t0 - 2 * hour, 10 * min - 2 * hour, 8), counted)
        assertEquals(2 * hour, counted.ageAt(Moment(t0, 10 * min, 8)))

        // without a boot count: by the wall clock, and at least as long ago as the phone is up
        val noCount = Outbox.fromJson(json, Moment(t0, 10 * min, -1)).calls.single().created
        assertEquals(2 * hour, noCount.ageAt(Moment(t0, 10 * min, -1)))
        assertEquals(30 * min, noCount.ageAt(Moment(t0 - day, 30 * min, -1)))
        assertEquals(3 * hour, noCount.ageAt(Moment(t0 + hour, 5 * min, -1)))
    }
}
