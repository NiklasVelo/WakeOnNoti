package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.actions.Delivery.Verdict.DELIVERED
import io.github.niklasvelo.wakeonnoti.actions.Delivery.Verdict.GIVE_UP
import io.github.niklasvelo.wakeonnoti.actions.Delivery.Verdict.RETRY
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class DeliveryTest {
    private val now = 1_764_900_000_000L  // 2025-12-05, any fixed time
    private fun at(ms: Long) = Moment(now + ms, 3_600_000 + ms, 7)

    @Test
    fun `the pause doubles from 5 s and stops growing at 10 min`() {
        val pauses = (1..10).map { Delivery.backoff(it) / 1000 }

        assertEquals(listOf(5L, 10, 20, 40, 80, 160, 320, 600, 600, 600), pauses)
        assertEquals(Delivery.FIRST_RETRY_MS, Delivery.backoff(0))
        assertEquals(Delivery.MAX_RETRY_MS, Delivery.backoff(10_000))  // no overflow
    }

    @Test
    fun `only 2xx is delivered`() {
        for (code in -1..599) assertEquals("$code", code in 200..299, Delivery.verdict(code) == DELIVERED)
    }

    @Test
    fun `429 and 5xx are tried again`() {
        for (code in listOf(429, 500, 501, 502, 503, 504, 599)) assertEquals("$code", RETRY, Delivery.verdict(code))
        // no valid answer at all (HttpURLConnection's -1)
        assertEquals(RETRY, Delivery.verdict(-1))
    }

    @Test
    fun `other 4xx and redirects are given up`() {
        val codes = listOf(400, 401, 403, 404, 405, 408, 410, 413, 422, 451, 499, 300, 301, 302, 304, 307, 308)

        for (code in codes) assertEquals("$code", GIVE_UP, Delivery.verdict(code))
    }

    @Test
    fun `a server that is down or overloaded is paused, a 500 pauses only its own call`() {
        for (code in listOf(429, 502, 503, 504, -1)) assertTrue("$code", Attempt.answer(code).pausesServer)
        for (code in listOf(500, 501, 505, 200, 404)) assertFalse("$code", Attempt.answer(code).pausesServer)
        assertTrue(Attempt.failed(ConnectException("refused"), "https://x.example").pausesServer)
    }

    @Test
    fun `no connection is tried again, a call that cannot work is not`() {
        val url = "https://hooks.example/a"
        val again = listOf(
            UnknownHostException("Unable to resolve host"), ConnectException("refused"),
            SocketTimeoutException("timeout"), SSLHandshakeException("reset"), IOException("unexpected end of stream"),
        )
        val never = listOf(
            MalformedURLException("unknown protocol: htp"), ProtocolException("Too many follow-up requests: 21"),
            IllegalArgumentException("bad header"), ClassCastException("not http"),
        )

        for (e in again) assertEquals(e.toString(), RETRY, Attempt.failed(e, url).verdict)
        for (e in never) assertEquals(e.toString(), GIVE_UP, Attempt.failed(e, url).verdict)
        assertFalse(Attempt.failed(IllegalArgumentException("x"), url).pausesServer)
    }

    @Test
    fun `an error message keeps no path, query or password of a URL`() {
        val url = "api.telegram.org/bot123456:SECRET/sendMessage?chat_id=42"
        assertEquals("no protocol: (the URL)", Attempt.failed(MalformedURLException("no protocol: $url"), url).error)

        val withScheme = "https://user:pw@hooks.example:8443/api/webhook/SECRET?token=SECRET"
        val message = Attempt.failed(IOException("cannot reach $withScheme now"), withScheme).error!!
        assertEquals("cannot reach https://hooks.example:8443 now", message)

        val other = Delivery.hideUrls("redirected to http://other.example/SECRET", withScheme)
        assertEquals("redirected to http://other.example", other)
    }

    @Test
    fun `the server is scheme, host and port, nothing else`() {
        val cases = mapOf(
            "https://api.telegram.org/bot123:SECRET/sendMessage?chat_id=1" to "https://api.telegram.org",
            "http://user:p@ss@HomeAssistant.Local:8123/api/webhook/x" to "http://homeassistant.local:8123",
            " HTTPS://ntfy.sh/topic" to "https://ntfy.sh",
            "http://10.0.2.2:18485/api/notify" to "http://10.0.2.2:18485",
            "http://[::1]:8080/x" to "http://[::1]:8080",
            "https://example.com?x=1" to "https://example.com",
            "https://example.com#frag" to "https://example.com",
            "ntfy.sh/topic" to "",
            "" to "",
            "https:///path" to "",
        )

        for ((url, server) in cases) assertEquals(url, server, Delivery.server(url))
    }

    @Test
    fun `Retry-After in seconds or as a date`() {
        assertEquals(120_000L, Delivery.parseRetryAfter("120", now))
        assertEquals(0L, Delivery.parseRetryAfter(" 0 ", now))
        // 2025-12-05T02:00:30Z is 30 s after now
        assertEquals(30_000L, Delivery.parseRetryAfter("Fri, 05 Dec 2025 02:00:30 GMT", now))
        assertEquals(0L, Delivery.parseRetryAfter("Fri, 05 Dec 2025 01:00:00 GMT", now))
        assertEquals(Delivery.MAX_AGE_MS, Delivery.parseRetryAfter("99999999999999999999", now))
        for (bad in listOf(null, "", "  ", "soon", "-5", "1.5", "120s")) assertNull("$bad", Delivery.parseRetryAfter(bad, now))
    }

    @Test
    fun `the server's Retry-After is never cut short, nor does it shorten the backoff`() {
        assertEquals(120_000L, Delivery.retryDelay(1, 120_000L))
        assertEquals(Delivery.backoff(6), Delivery.retryDelay(6, 2_000L))
        assertEquals(Delivery.backoff(3), Delivery.retryDelay(3, null))
        assertEquals(Delivery.MAX_AGE_MS, Delivery.retryDelay(1, 7 * Delivery.MAX_AGE_MS))
    }

    @Test
    fun `the log says a failure once, then how it ended`() {
        val call = call()
        val box = Outbox(listOf(call))

        val first = Delivery.report(box.record(call, Attempt.answer(503), at(0)), at(0))!!
        assertEquals(LogKind.ERROR, first.kind)
        assertEquals("Webhook for \"Doorbell\": HTTP 503, will retry", first.title)

        val retried = box.calls.single()
        assertNull(Delivery.report(box.record(retried, Attempt.answer(503), at(5_000)), at(5_000)))

        val later = at(12 * 60_000)
        val ok = Delivery.report(box.record(box.calls.single(), Attempt.answer(200), later), later)!!
        assertEquals(LogKind.INFO, ok.kind)
        assertEquals("Webhook for \"Doorbell\": HTTP 200", ok.title)
        assertEquals("https://hooks.example\nGot through on attempt 3, 12 min after the notification.", ok.text)

        val once = Delivery.report(Outbox(listOf(call)).record(call, Attempt.answer(204), at(59_000)), at(59_000))!!
        assertEquals("https://hooks.example", once.text)

        // no attempt while there was no network, then the first one got through
        val offline = at(2 * 3_600_000L + 3 * 60_000)
        val waited = Delivery.report(Outbox(listOf(call)).record(call, Attempt.answer(200), offline), offline)!!
        assertEquals("https://hooks.example\nSent 2 h 3 min after the notification.", waited.text)

        val gone = Delivery.report(Outbox(listOf(call)).record(call, Attempt.answer(404), at(0)), at(0))!!
        assertEquals(LogKind.ERROR, gone.kind)
        assertEquals("Webhook for \"Doorbell\": HTTP 404, not retried", gone.title)
    }

    @Test
    fun `the log never shows the URL's path or query, the headers or the body`() {
        val secret = call(
            url = "https://user:PASSWORD@api.telegram.org/bot123:BOTTOKEN/sendMessage?chat_id=4242&text=Wake",
            headers = listOf("Authorization" to "Bearer HEADERTOKEN", "Content-Type" to "text/plain"),
            body = "the BODYTEXT of a message",
        )
        val box = Outbox(listOf(secret))
        val reports = listOfNotNull(
            Delivery.report(box.record(secret, Attempt.answer(503), at(0)), at(0)),
            Delivery.report(box.record(secret, Attempt.failed(IOException("bad ${secret.url}"), secret.url), at(0)), at(0)),
            Delivery.report(Outbox(listOf(secret)).record(secret, Attempt.answer(200), at(0)), at(0)),
            Delivery.report(Outbox(listOf(secret)).record(secret, Attempt.answer(403), at(0)), at(0)),
        ) + Delivery.report(listOf(Outbox.Dropped(secret, Outbox.Reason.EXPIRED), Outbox.Dropped(secret, Outbox.Reason.FULL)))

        assertEquals(6, reports.size)
        for (r in reports) {
            val shown = r.title + "\n" + r.text
            for (hidden in listOf("PASSWORD", "BOTTOKEN", "4242", "Wake", "HEADERTOKEN", "Bearer", "BODYTEXT", "sendMessage")) {
                assertFalse("$hidden in: $shown", shown.contains(hidden))
            }
            assertTrue(shown, shown.contains("https://api.telegram.org"))
        }
    }

    @Test
    fun `calls dropped together make one entry per reason`() {
        val a = call(id = "a", rule = "Doorbell").copy(attempts = 37, last = "HTTP 503")
        val b = call(id = "b", rule = "Mum")
        val c = call(id = "c", rule = "Boss")

        val reports = Delivery.report(
            listOf(Outbox.Dropped(a, Outbox.Reason.EXPIRED), Outbox.Dropped(b, Outbox.Reason.EXPIRED), Outbox.Dropped(c, Outbox.Reason.FULL)),
        )

        assertEquals(2, reports.size)
        assertEquals("2 webhooks dropped: not delivered within 24 hours", reports[0].title)
        assertEquals(
            "“Doorbell” to https://hooks.example: 37 attempts, last: HTTP 503\n“Mum” to https://hooks.example: not tried yet",
            reports[0].text,
        )
        assertEquals("Webhook for \"Boss\" dropped: 100 newer ones were waiting", reports[1].title)
        assertTrue(reports.all { it.kind == LogKind.ERROR })
        assertTrue(Delivery.report(emptyList()).isEmpty())
    }

    @Test
    fun `spans read as seconds, minutes, hours`() {
        assertEquals("0 s", Delivery.span(-5))
        assertEquals("59 s", Delivery.span(59_999))
        assertEquals("12 min", Delivery.span(12 * 60_000 + 30_000))
        assertEquals("3 h 5 min", Delivery.span((3 * 60 + 5) * 60_000L))
    }

    private fun call(
        id: String = "1",
        rule: String = "Doorbell",
        url: String = "https://hooks.example/a",
        headers: List<Pair<String, String>> = emptyList(),
        body: String? = "{}",
    ) = PendingCall(id, rule, url, "POST", headers, body, created = at(0))
}
