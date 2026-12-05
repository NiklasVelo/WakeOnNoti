package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Moment
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxTest {
    private val t0 = 1_764_900_000_000L
    private val hour = 3_600_000L
    /** The clock since boot at [t0]. */
    private val e0 = 5 * hour

    /** [ms] after [t0], by both clocks, in boot 7. */
    private fun at(ms: Long) = Moment(t0 + ms, e0 + ms, 7)

    private fun call(id: String, ms: Long = 0, url: String = "https://hooks.example/$id") =
        PendingCall(id, "Rule $id", url, "POST", listOf("Content-Type" to "text/plain"), "body $id", created = at(ms))

    private fun Outbox.sendNext(now: Moment, attempt: Attempt): Outbox.Outcome {
        val next = next(now) ?: throw AssertionError("nothing due at ${now.time - t0} ms")
        return record(next, attempt, now)
    }

    @Test
    fun `a new call is due at once, oldest first`() {
        val box = Outbox()
        box.add(call("b", 1), at(1))
        box.add(call("a", 0), at(1))  // came first, queued a moment later

        assertEquals(listOf("a", "b"), box.calls.map { it.id })
        assertEquals("a", box.next(at(1))?.id)
        assertEquals(0L, box.untilNext(at(1)))
    }

    @Test
    fun `a delivered or given up call is gone`() {
        val box = Outbox(listOf(call("a"), call("b", 1)))

        assertTrue(box.sendNext(at(0), Attempt.answer(200)) is Outbox.Outcome.Delivered)
        assertTrue(box.sendNext(at(1), Attempt.answer(404)) is Outbox.Outcome.GaveUp)
        assertTrue(box.isEmpty())
        assertNull(box.next(at(1)))
        assertNull(box.untilNext(at(1)))
    }

    @Test
    fun `a failed call waits for its retry, with growing pauses`() {
        val box = Outbox(listOf(call("a")))
        var now = 0L
        val waited = mutableListOf<Long>()

        repeat(5) {
            val outcome = box.sendNext(at(now), Attempt.answer(503)) as Outbox.Outcome.Retrying
            waited += outcome.delay / 1000
            assertNull(box.next(at(now + outcome.delay - 1)))
            assertEquals(outcome.delay, box.untilNext(at(now)))
            now += outcome.delay
        }

        assertEquals(listOf(5L, 10, 20, 40, 80), waited)
        val call = box.calls.single()
        assertEquals(5, call.attempts)
        assertEquals("HTTP 503", call.last)
        assertEquals(Wait(at(now - 80_000), 80_000), call.wait)
        assertTrue(box.sendNext(at(now), Attempt.answer(200)) is Outbox.Outcome.Delivered)
    }

    @Test
    fun `a server that is down gets one call per pause, and the rest go oldest first once it is back`() {
        val box = Outbox(listOf(call("a"), call("b", 1), call("other", 2, "https://elsewhere.example/x")))

        box.sendNext(at(0), Attempt.failed(java.net.ConnectException("refused"), "https://hooks.example/a"))

        // b waits for the server's pause, the other server is not held up
        assertEquals("other", box.next(at(10))?.id)
        box.sendNext(at(10), Attempt.answer(200))
        assertNull(box.next(at(4_999)))
        assertEquals(1L, box.untilNext(at(4_999)))

        assertEquals("a", box.next(at(5_000))?.id)
        box.sendNext(at(5_000), Attempt.answer(204))
        assertEquals("b", box.next(at(5_000))?.id)
        box.sendNext(at(5_000), Attempt.answer(204))
        assertTrue(box.isEmpty())
    }

    @Test
    fun `a 500 holds up only its own call`() {
        val box = Outbox(listOf(call("poison"), call("b", 1)))

        box.sendNext(at(0), Attempt.answer(500))

        assertEquals("b", box.next(at(1))?.id)
        assertEquals(0L, box.pauseLeft("https://hooks.example", at(1)))
    }

    @Test
    fun `Retry-After pauses the server for as long as it asks`() {
        val box = Outbox(listOf(call("a"), call("b", 1)))

        val outcome = box.sendNext(at(0), Attempt.answer(429, "120")) as Outbox.Outcome.Retrying

        assertEquals(120_000L, outcome.delay)
        assertEquals(120_000L, box.pauseLeft("https://hooks.example", at(0)))
        assertNull(box.next(at(119_999)))
        assertEquals(120_000L, box.untilNext(at(0)))
        assertEquals("a", box.next(at(120_000))?.id)
    }

    @Test
    fun `a call that gets through ends its server's pause`() {
        val box = Outbox(listOf(call("a")), mapOf("https://hooks.example" to Wait(at(0), 60_000)))

        assertNull(box.next(at(0)))
        box.sendNext(at(60_000), Attempt.answer(200))
        box.add(call("b", 61_000), at(61_000))

        assertEquals(0L, box.pauseLeft("https://hooks.example", at(61_000)))
        assertEquals("b", box.next(at(61_000))?.id)
    }

    @Test
    fun `at most 100 wait, the oldest goes first`() {
        val box = Outbox()
        val dropped = (0..104).flatMap { i -> box.add(call("c$i", i.toLong()), at(i.toLong())) }

        assertEquals(Delivery.MAX_WAITING, box.size)
        assertEquals((0..4).map { "c$it" }, dropped.map { it.call.id })
        assertTrue(dropped.all { it.reason == Outbox.Reason.FULL })
        assertEquals("c5", box.calls.first().id)
        assertEquals("c104", box.calls.last().id)
    }

    @Test
    fun `nothing waits longer than 24 hours`() {
        val box = Outbox(listOf(call("old"), call("young", hour)))

        assertTrue(box.expire(at(24 * hour - 1)).isEmpty())
        val dropped = box.expire(at(24 * hour))

        assertEquals(listOf("old"), dropped.map { it.call.id })
        assertEquals(Outbox.Reason.EXPIRED, dropped.single().reason)
        assertEquals(listOf("young"), box.calls.map { it.id })

        // adding drops what expired too, before it counts the queue
        val more = box.add(call("new", 25 * hour), at(25 * hour))
        assertEquals(listOf("young" to Outbox.Reason.EXPIRED), more.map { it.call.id to it.reason })
        assertEquals(listOf("new"), box.calls.map { it.id })
    }

    @Test
    fun `a call dropped while it was being sent does not come back`() {
        val box = Outbox(listOf(call("a")))
        val sending = box.next(at(0))!!
        box.expire(at(24 * hour))

        assertTrue(box.record(sending, Attempt.answer(503), at(24 * hour)) is Outbox.Outcome.GaveUp)
        assertTrue(box.isEmpty())
        assertEquals(0L, box.pauseLeft("https://hooks.example", at(24 * hour)))
    }

    @Test
    fun `the queue reads back what it wrote`() {
        val unicode = PendingCall(
            id = "u", rule = "Mum “home”", url = "https://hooks.example/x?a=%C3%A4&b=1", method = "PUT",
            headers = listOf("X-Token" to "abc: def", "Content-Type" to "application/json; charset=utf-8", "A" to ""),
            body = "{\"text\": \"line\\nbreak \\\"quoted\\\" ä 😀\"}",
            created = at(0), attempts = 3, wait = Wait(at(30_000), 40_000), last = "failed: timeout",
        )
        val get = PendingCall("g", "Get", "https://ntfy.sh/topic?message=hi", "GET", emptyList(), null, created = at(1))
        val box = Outbox(listOf(unicode, get), mapOf("https://hooks.example" to Wait(at(30_000), 40_000)))

        val written = box.toJson()
        val read = Outbox.fromJson(JSONObject(written.toString()), at(31_000))

        assertEquals(listOf(unicode, get), read.calls)
        assertNull(read.calls[1].body)
        assertEquals(39_000L, read.pauseLeft("https://hooks.example", at(31_000)))
        assertEquals(written.toString(), read.toJson().toString())
        // times by both clocks, [time, clock since boot, boot count]
        assertEquals(Outbox.FORMAT, written.getInt("format"))
        val kept = written.getJSONArray("calls").getJSONObject(0)
        assertEquals("[$t0,$e0,7]", kept.getJSONArray("created").toString())
        assertEquals("[${t0 + 30_000},${e0 + 30_000},7]", kept.getJSONObject("wait").getJSONArray("from").toString())
        assertEquals(40_000L, kept.getJSONObject("wait").getLong("ms"))
    }

    @Test
    fun `a call that does not read is left out, the rest stay`() {
        val then = "[$t0, $e0, 7]"
        val json = JSONObject(
            """
            {"format": 2, "calls": [
              {"id": "ok", "rule": "R", "url": "https://hooks.example/a", "method": "POST", "headers": [["A", "1"]],
               "body": "b", "created": $then},
              {"id": "no url", "method": "POST", "created": $then},
              {"id": "bad header", "url": "https://x.example", "method": "POST", "headers": [["A"]], "created": $then},
              {"id": "bad time", "url": "https://x.example", "method": "POST", "created": [$t0, $e0]},
              {"id": "bad wait", "url": "https://x.example", "method": "POST", "created": $then, "wait": {"ms": 5}},
              "not an object"
            ], "paused": {"https://gone.example": {"from": $then, "ms": 1000}, "https://hooks.example": "soon"}}
            """,
        )

        val read = Outbox.fromJson(json, at(0))

        assertEquals(listOf("ok"), read.calls.map { it.id })
        val ok = read.calls.single()
        // fields a newer version may add or an older one left out fall back
        assertEquals(0, ok.attempts)
        assertEquals(Wait(at(0), 0), ok.wait)
        assertEquals("", ok.last)
        // a pause for a server nothing waits for is not kept, nor one that does not read
        assertEquals(0L, read.pauseLeft("https://gone.example", at(0)))
        assertEquals(0L, read.pauseLeft("https://hooks.example", at(0)))
        assertTrue(Outbox.fromJson(JSONObject(), at(0)).isEmpty())
    }

    @Test
    fun `the queue keeps the call as it goes out, not the rule`() {
        val e = NotiEvent(pkg = "org.example.chat", appName = "Chat", title = "Anna", text = "Say \"hi\"\nnow", time = t0)
        val rule = RuleAction.Webhook(
            url = "https://hooks.example/{app}?t={title}",
            method = "post",
            headers = "Authorization: Bearer abc\nX-Text: {text}\nnot a header",
        )

        val post = Webhook.prepare(rule, "Doorbell", e, at(5))

        assertEquals("https://hooks.example/Chat?t=Anna", post.url)
        assertEquals("POST", post.method)
        assertEquals(
            listOf("Authorization" to "Bearer abc", "X-Text" to "Say \"hi\" now", "Content-Type" to "application/json; charset=utf-8"),
            post.headers,
        )
        val sent = JSONObject(post.body!!)
        assertEquals("Say \"hi\"\nnow", sent.getString("text"))
        assertEquals("Doorbell", post.rule)
        assertEquals(at(5), post.created)
        assertEquals(Wait(at(5), 0), post.wait)
        assertEquals(0, post.attempts)

        // its own Content-Type stays the only one; plain text stays plain
        val text = Webhook.prepare(
            rule.copy(headers = "content-type: text/markdown", body = "{title}: {text}"), "Doorbell", e, at(0),
        )
        assertEquals(listOf("content-type" to "text/markdown"), text.headers)
        assertEquals("Anna: Say \"hi\"\nnow", text.body)

        val get = Webhook.prepare(rule.copy(method = "GET", headers = ""), "Doorbell", e, at(0))
        assertNull(get.body)
        assertTrue(get.headers.isEmpty())

        // and it reads back from the file as it was
        assertEquals(post, Outbox.fromJson(JSONObject(Outbox(listOf(post)).toJson().toString()), at(5)).calls.single())
    }
}
