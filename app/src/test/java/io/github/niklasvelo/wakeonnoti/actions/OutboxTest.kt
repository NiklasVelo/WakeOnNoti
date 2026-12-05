package io.github.niklasvelo.wakeonnoti.actions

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

    private fun call(id: String, at: Long = t0, url: String = "https://hooks.example/$id") =
        PendingCall(id, "Rule $id", url, "POST", listOf("Content-Type" to "text/plain"), "body $id", created = at)

    private fun Outbox.sendNext(now: Long, attempt: Attempt): Outbox.Outcome {
        val next = next(now) ?: throw AssertionError("nothing due at ${now - t0} ms")
        return record(next, attempt, now)
    }

    @Test
    fun `a new call is due at once, oldest first`() {
        val box = Outbox()
        box.add(call("b", t0 + 1), t0 + 1)
        box.add(call("a", t0), t0 + 1)  // came first, queued a moment later

        assertEquals(listOf("a", "b"), box.calls.map { it.id })
        assertEquals("a", box.next(t0 + 1)?.id)
        assertEquals(t0, box.nextWake())
    }

    @Test
    fun `a delivered or given up call is gone`() {
        val box = Outbox(listOf(call("a"), call("b", t0 + 1)))

        assertTrue(box.sendNext(t0, Attempt.answer(200)) is Outbox.Outcome.Delivered)
        assertTrue(box.sendNext(t0 + 1, Attempt.answer(404)) is Outbox.Outcome.GaveUp)
        assertTrue(box.isEmpty())
        assertNull(box.next(t0 + 1))
        assertNull(box.nextWake())
    }

    @Test
    fun `a failed call waits for its retry, with growing pauses`() {
        val box = Outbox(listOf(call("a")))
        var now = t0
        val waited = mutableListOf<Long>()

        repeat(5) {
            val outcome = box.sendNext(now, Attempt.answer(503)) as Outbox.Outcome.Retrying
            waited += outcome.delay / 1000
            assertNull(box.next(now + outcome.delay - 1))
            now += outcome.delay
        }

        assertEquals(listOf(5L, 10, 20, 40, 80), waited)
        val call = box.calls.single()
        assertEquals(5, call.attempts)
        assertEquals("HTTP 503", call.last)
        assertEquals(now, call.nextAt)
        assertTrue(box.sendNext(now, Attempt.answer(200)) is Outbox.Outcome.Delivered)
    }

    @Test
    fun `a server that is down gets one call per pause, and the rest go oldest first once it is back`() {
        val box = Outbox(listOf(call("a"), call("b", t0 + 1), call("other", t0 + 2, "https://elsewhere.example/x")))

        box.sendNext(t0, Attempt.failed(java.net.ConnectException("refused"), "https://hooks.example/a"))

        // b waits for the server's pause, the other server is not held up
        assertEquals("other", box.next(t0 + 10)?.id)
        box.sendNext(t0 + 10, Attempt.answer(200))
        assertNull(box.next(t0 + 4_999))
        assertEquals(t0 + 5_000, box.nextWake())

        assertEquals("a", box.next(t0 + 5_000)?.id)
        box.sendNext(t0 + 5_000, Attempt.answer(204))
        assertEquals("b", box.next(t0 + 5_000)?.id)
        box.sendNext(t0 + 5_000, Attempt.answer(204))
        assertTrue(box.isEmpty())
    }

    @Test
    fun `a 500 holds up only its own call`() {
        val box = Outbox(listOf(call("poison"), call("b", t0 + 1)))

        box.sendNext(t0, Attempt.answer(500))

        assertEquals("b", box.next(t0 + 1)?.id)
        assertEquals(0L, box.pausedUntil("https://hooks.example"))
    }

    @Test
    fun `Retry-After pauses the server for as long as it asks`() {
        val box = Outbox(listOf(call("a"), call("b", t0 + 1)))

        val outcome = box.sendNext(t0, Attempt.answer(429, "120")) as Outbox.Outcome.Retrying

        assertEquals(120_000L, outcome.delay)
        assertEquals(t0 + 120_000, box.pausedUntil("https://hooks.example"))
        assertNull(box.next(t0 + 119_999))
        assertEquals(t0 + 120_000, box.nextWake())
        assertEquals("a", box.next(t0 + 120_000)?.id)
    }

    @Test
    fun `a call that gets through ends its server's pause`() {
        val box = Outbox(listOf(call("a")), mapOf("https://hooks.example" to t0 + 60_000))

        assertNull(box.next(t0))
        box.sendNext(t0 + 60_000, Attempt.answer(200))
        box.add(call("b", t0 + 61_000), t0 + 61_000)

        assertEquals(0L, box.pausedUntil("https://hooks.example"))
        assertEquals("b", box.next(t0 + 61_000)?.id)
    }

    @Test
    fun `at most 100 wait, the oldest goes first`() {
        val box = Outbox()
        val dropped = (0..104).flatMap { i -> box.add(call("c$i", t0 + i), t0 + i) }

        assertEquals(Delivery.MAX_WAITING, box.size)
        assertEquals((0..4).map { "c$it" }, dropped.map { it.call.id })
        assertTrue(dropped.all { it.reason == Outbox.Reason.FULL })
        assertEquals("c5", box.calls.first().id)
        assertEquals("c104", box.calls.last().id)
    }

    @Test
    fun `nothing waits longer than 24 hours`() {
        val box = Outbox(listOf(call("old"), call("young", t0 + hour)))

        assertTrue(box.expire(t0 + 24 * hour - 1).isEmpty())
        val dropped = box.expire(t0 + 24 * hour)

        assertEquals(listOf("old"), dropped.map { it.call.id })
        assertEquals(Outbox.Reason.EXPIRED, dropped.single().reason)
        assertEquals(listOf("young"), box.calls.map { it.id })

        // adding drops what expired too, before it counts the queue
        val more = box.add(call("new", t0 + 25 * hour), t0 + 25 * hour)
        assertEquals(listOf("young" to Outbox.Reason.EXPIRED), more.map { it.call.id to it.reason })
        assertEquals(listOf("new"), box.calls.map { it.id })
    }

    @Test
    fun `a call dropped while it was being sent does not come back`() {
        val box = Outbox(listOf(call("a")))
        val sending = box.next(t0)!!
        box.expire(t0 + 24 * hour)

        assertTrue(box.record(sending, Attempt.answer(503), t0 + 24 * hour) is Outbox.Outcome.GaveUp)
        assertTrue(box.isEmpty())
        assertEquals(0L, box.pausedUntil("https://hooks.example"))
    }

    @Test
    fun `the queue reads back what it wrote`() {
        val unicode = PendingCall(
            id = "u", rule = "Mum “home”", url = "https://hooks.example/x?a=%C3%A4&b=1", method = "PUT",
            headers = listOf("X-Token" to "abc: def", "Content-Type" to "application/json; charset=utf-8", "A" to ""),
            body = "{\"text\": \"line\\nbreak \\\"quoted\\\" ä 😀\"}",
            created = t0, attempts = 3, nextAt = t0 + 40_000, last = "failed: timeout",
        )
        val get = PendingCall("g", "Get", "https://ntfy.sh/topic?message=hi", "GET", emptyList(), null, created = t0 + 1)
        val box = Outbox(listOf(unicode, get), mapOf("https://hooks.example" to t0 + 40_000))

        val read = Outbox.fromJson(JSONObject(box.toJson().toString()))

        assertEquals(listOf(unicode, get), read.calls)
        assertNull(read.calls[1].body)
        assertEquals(t0 + 40_000, read.pausedUntil("https://hooks.example"))
        assertEquals(box.toJson().toString(), read.toJson().toString())
    }

    @Test
    fun `a call that does not read is left out, the rest stay`() {
        val json = JSONObject(
            """
            {"format": 1, "calls": [
              {"id": "ok", "rule": "R", "url": "https://hooks.example/a", "method": "POST", "headers": [["A", "1"]],
               "body": "b", "created": $t0},
              {"id": "no url", "method": "POST", "created": $t0},
              {"id": "bad header", "url": "https://x.example", "method": "POST", "headers": [["A"]], "created": $t0},
              "not an object"
            ], "paused": {"https://gone.example": ${t0 + 1000}}}
            """,
        )

        val read = Outbox.fromJson(json)

        assertEquals(listOf("ok"), read.calls.map { it.id })
        val ok = read.calls.single()
        // fields a newer version may add or an older one left out fall back
        assertEquals(0, ok.attempts)
        assertEquals(t0, ok.nextAt)
        assertEquals("", ok.last)
        // a pause for a server nothing waits for is not kept
        assertEquals(0L, read.pausedUntil("https://gone.example"))
        assertTrue(Outbox.fromJson(JSONObject()).isEmpty())
    }

    @Test
    fun `the queue keeps the call as it goes out, not the rule`() {
        val e = NotiEvent(pkg = "org.example.chat", appName = "Chat", title = "Anna", text = "Say \"hi\"\nnow", time = t0)
        val rule = RuleAction.Webhook(
            url = "https://hooks.example/{app}?t={title}",
            method = "post",
            headers = "Authorization: Bearer abc\nX-Text: {text}\nnot a header",
        )

        val post = Webhook.prepare(rule, "Doorbell", e, t0 + 5)

        assertEquals("https://hooks.example/Chat?t=Anna", post.url)
        assertEquals("POST", post.method)
        assertEquals(
            listOf("Authorization" to "Bearer abc", "X-Text" to "Say \"hi\" now", "Content-Type" to "application/json; charset=utf-8"),
            post.headers,
        )
        val sent = JSONObject(post.body!!)
        assertEquals("Say \"hi\"\nnow", sent.getString("text"))
        assertEquals("Doorbell", post.rule)
        assertEquals(t0 + 5, post.created)
        assertEquals(t0 + 5, post.nextAt)
        assertEquals(0, post.attempts)

        // its own Content-Type stays the only one; plain text stays plain
        val text = Webhook.prepare(
            rule.copy(headers = "content-type: text/markdown", body = "{title}: {text}"), "Doorbell", e, t0,
        )
        assertEquals(listOf("content-type" to "text/markdown"), text.headers)
        assertEquals("Anna: Say \"hi\"\nnow", text.body)

        val get = Webhook.prepare(rule.copy(method = "GET", headers = ""), "Doorbell", e, t0)
        assertNull(get.body)
        assertTrue(get.headers.isEmpty())

        // and it reads back from the file as it was
        assertEquals(post, Outbox.fromJson(JSONObject(Outbox(listOf(post)).toJson().toString())).calls.single())
    }
}
