package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Credentials
import io.github.niklasvelo.wakeonnoti.data.LogEntry
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.Moment
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * What a server's status makes of a call: only a 2xx is delivered, and a redirect says in the log
 * where it points (task #1412).
 *
 * The requests go to a server of the test's own on 127.0.0.1, sent by the JVM's HttpURLConnection.
 * The phone's follows redirects differently: on Android 15 a POST or PUT answered with 301, 302 or
 * 303 was sent on as a GET without its body. So the tests hold that neither is followed at all.
 */
class WebhookStatusTest {
    private val now = 1_764_900_000_000L
    private fun at(ms: Long) = Moment(now + ms, 3_600_000 + ms, 7)

    /**
     * "/302?to=/200" answers 302 with "Location: /200", "/503" a plain 503. [got] holds every
     * request as "METHOD path body-length".
     */
    private class Server : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${socket.localPort}"
        val got = CopyOnWriteArrayList<String>()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    try {
                        socket.accept().use(::answer)
                    } catch (_: IOException) {
                        // closed, or a client that went away
                    }
                }
            }
        }

        private fun answer(client: Socket) {
            client.soTimeout = 10_000
            val input = client.getInputStream()
            val head = ByteArrayOutputStream()
            while (!head.toString("ISO-8859-1").endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) return
                head.write(b)
            }
            val lines = head.toString("ISO-8859-1").trimEnd().split("\r\n")
            val (method, path) = lines.first().split(" ")
            val length = lines.firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toInt() ?: 0
            repeat(length) { input.read() }
            got += "$method $path $length"

            val status = path.removePrefix("/").substringBefore('?').toInt()
            val to = path.substringAfter("?to=", "").takeIf { it.isNotEmpty() }?.let { URLDecoder.decode(it, "UTF-8") }
            val answer = listOfNotNull(
                "HTTP/1.1 $status Whatever", to?.let { "Location: $it" }, "Content-Length: 0", "Connection: close",
            )
            client.getOutputStream().apply { write((answer.joinToString("\r\n") + "\r\n\r\n").toByteArray()); flush() }
        }

        override fun close() = socket.close()
    }

    private val server = Server()

    @After
    fun stop() = server.close()

    private fun redirect(code: Int, to: String) = "/$code?to=${URLEncoder.encode(to, "UTF-8")}"

    private fun call(method: String, url: String, headers: String = "") = Webhook.prepare(
        RuleAction.Webhook(url = url, method = method, headers = headers, body = "hello"), "Doorbell",
        NotiEvent(pkg = "org.example.chat", appName = "Chat", title = "Anna", text = "wake up", time = now), at(0),
    )

    private fun send(method: String, path: String): Attempt {
        server.got.clear()
        return WebhookQueue.attempt(call(method, server.base + path))
    }

    private val note = "Not counted as delivered. If that is the right address, put it into the webhook's URL."

    // ------------------------------------------------------------- 2xx, 4xx, 5xx --

    @Test
    fun `a 2xx is delivered, whatever the method`() {
        for (method in Webhook.METHODS) {
            for (code in listOf(200, 201, 202, 204)) {
                val attempt = send(method, "/$code")
                assertEquals("$method $code", Delivery.Verdict.DELIVERED, attempt.verdict)
                assertEquals("HTTP $code", attempt.result)
                assertNull(Delivery.redirectNote(call(method, server.base), attempt))
            }
        }
    }

    @Test
    fun `a 4xx is a failure that is not tried again, a 5xx one that is`() {
        for (method in Webhook.METHODS) {
            for (code in listOf(400, 403, 404, 410)) {
                val attempt = send(method, "/$code")
                assertEquals("$method $code", Delivery.Verdict.GIVE_UP, attempt.verdict)
                assertEquals("HTTP $code", attempt.result)
                assertNull(Delivery.redirectNote(call(method, server.base), attempt))
            }
            for (code in listOf(500, 502, 503)) {
                val attempt = send(method, "/$code")
                assertEquals("$method $code", Delivery.Verdict.RETRY, attempt.verdict)
                assertEquals("HTTP $code", attempt.result)
            }
        }
    }

    // ---------------------------------------------------------------------- 3xx --

    @Test
    fun `a redirected POST or PUT is not followed, and fails`() {
        for (method in listOf("POST", "PUT")) {
            for (code in listOf(300, 301, 302, 303, 307, 308)) {
                val attempt = send(method, redirect(code, "/200"))

                // one request, with its body: the new address was never asked
                assertEquals("$method $code", listOf("$method ${redirect(code, "/200")} 5"), server.got.toList())
                assertEquals("HTTP $code redirect", attempt.result)
                assertEquals(Delivery.Verdict.GIVE_UP, attempt.verdict)
                assertEquals("${server.base}/200", attempt.location)
            }
        }
    }

    @Test
    fun `a GET is taken along, and what answers at the new address counts`() {
        // 308 is left out: the JVM does not follow it, Android does for a GET
        for (code in listOf(301, 302, 303, 307)) {
            val attempt = send("GET", redirect(code, "/204"))
            assertEquals("$code", Delivery.Verdict.DELIVERED, attempt.verdict)
            assertEquals("HTTP 204", attempt.result)
            assertEquals(listOf("GET ${redirect(code, "/204")} 0", "GET /204 0"), server.got.toList())
        }
        assertEquals("HTTP 404", send("GET", redirect(302, "/404")).result)
        assertEquals(Delivery.Verdict.RETRY, send("GET", redirect(302, "/503")).verdict)
    }

    @Test
    fun `a GET redirect that is not followed fails too, such as from http to https`() {
        val attempt = send("GET", redirect(301, "https://hooks.example/new"))

        assertEquals("HTTP 301 redirect", attempt.result)
        assertEquals(Delivery.Verdict.GIVE_UP, attempt.verdict)
        assertEquals("https://hooks.example/new", attempt.location)
        assertEquals(1, server.got.size)
    }

    @Test
    fun `the queue gives a redirected call up at once, and the log names where it points`() {
        // a relative Location is shown as the whole address
        val call = call("POST", server.base + redirect(302, "/new/hook"))
        val box = Outbox(listOf(call))

        val outcome = box.record(call, WebhookQueue.attempt(call), at(0))

        assertTrue(outcome is Outbox.Outcome.GaveUp)
        assertTrue(box.isEmpty())
        val report = Delivery.report(outcome, at(0))!!
        assertEquals(LogKind.ERROR, report.kind)
        assertEquals("Webhook for \"Doorbell\": HTTP 302 redirect, not retried", report.title)
        assertEquals("${server.base}\nRedirects to ${server.base}/new/hook\n$note", report.text)
        // as the log reads it back at the next start
        val entry = LogEntry(now, report.kind, report.title, report.text)
        assertEquals(entry, Credentials.maskOldEntry(entry))
    }

    @Test
    fun `a redirect after failed attempts says both`() {
        val call = call("POST", "http://hooks.example/a")
        val box = Outbox(listOf(call))
        box.record(call, Attempt.answer(503), at(0))

        val outcome = box.record(box.calls.single(), Attempt.answer(308, location = "https://hooks.example/a"), at(5_000))

        assertEquals(
            "http://hooks.example\nRedirects to https://hooks.example/a\n$note\nGiven up on attempt 2.",
            Delivery.report(outcome, at(5_000))!!.text,
        )
    }

    @Test
    fun `the address in the log holds no user info, query, password or token`() {
        // made up, and put together from parts: GitHub's push protection rejects it in one piece
        val botToken = "123456789:" + "AAHk3vLq9xZ0" + "aBcDeFgHiJkLmNoPqRsTuVw"
        val call = call(
            "POST", "http://api.telegram.org/bot$botToken/sendMessage?chat_id=4242",
            headers = "Authorization: Bearer geheim-token-wort",
        )
        fun shown(location: String) = Delivery.redirectNote(call, Attempt.answer(301, location = location))!!.lines().first()

        assertEquals(
            "Redirects to https://api.telegram.org/bot***/sendMessage?…",
            shown("https://user:" + "PASSWORD@api.telegram.org/bot$botToken/sendMessage?chat_id=4242&text=Wake+up#frag"),
        )
        // what the call sends in a header, repeated in the address
        assertEquals("Redirects to https://login.example/session/***/x", shown("https://login.example/session/geheim-token-wort/x"))
        // a key the call never had
        assertEquals("Redirects to https://hooks.example:8443/h/***", shown("https://hooks.example:8443/h/" + "aB3dE5gH" + "7jK9mN1p"))
        assertEquals("Redirects to https://login.example?…", shown("https://login.example?next=%2Fbot$botToken"))
        assertEquals("Redirects to https://login.example/", shown("https://login.example/#token=abc"))
    }

    @Test
    fun `a redirect without an address to show says so`() {
        val call = call("POST", "https://hooks.example/a")
        val none = "The server redirects, but names no address that could be shown. Check the webhook's URL."

        assertEquals(none, Delivery.redirectNote(call, Attempt.answer(302)))
        assertEquals(none, Delivery.redirectNote(call, Attempt.answer(302, location = "mailto:someone@example.org")))

        val attempt = send("POST", "/302")
        assertEquals("HTTP 302 redirect", attempt.result)
        assertEquals(Delivery.Verdict.GIVE_UP, attempt.verdict)
        assertNull(attempt.location)
    }
}
