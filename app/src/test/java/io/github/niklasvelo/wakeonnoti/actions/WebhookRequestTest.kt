package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Moment
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * From a rule's webhook and a notification to the request: what the placeholders become, and what
 * arrives at a server. The queue's rules are in OutboxTest and DeliveryTest, the body's kind in
 * WebhookBodyTest.
 *
 * The requests go to a server of the test's own on 127.0.0.1, sent by the JVM's HttpURLConnection.
 * The phone has its own implementation of it, so this shows what WakeOnNoti hands over, not every
 * byte the phone writes.
 */
class WebhookRequestTest {
    private val zone = TimeZone.getDefault()
    private val locale = Locale.getDefault()

    @Before
    fun inBerlin() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))

    @After
    fun restore() {
        TimeZone.setDefault(zone)
        Locale.setDefault(locale)
    }

    private fun at(instant: String) = Instant.parse(instant).toEpochMilli()

    private val event = NotiEvent(
        pkg = "org.example.chat", appName = "Chat", title = "Anna", text = "wake up", time = at("2026-12-05T06:00:00Z"),
    )

    private fun prepare(hook: RuleAction.Webhook, e: NotiEvent = event, rule: String = "Doorbell") =
        Webhook.prepare(hook, rule, e, Moment(at("2026-12-05T06:20:00Z"), 3_600_000, 7))

    private fun PendingCall.header(name: String) = headers.toMap()[name]

    private val all = "{rule}|{app}|{package}|{title}|{text}|{time}"

    // ---------------------------------------------------------- placeholders --

    @Test
    fun `every placeholder is filled, in the URL, the headers and the body`() {
        assertEquals("{rule} {app} {package} {title} {text} {time}", Webhook.PLACEHOLDERS)
        val call = prepare(RuleAction.Webhook(url = "https://hooks.example/?v=$all", headers = "X-All: $all", body = all))
        val filled = "Doorbell|Chat|org.example.chat|Anna|wake up|2026-12-05T07:00:00+01:00"
        assertEquals(filled, call.header("X-All"))
        assertEquals(filled, call.body)
        assertEquals(
            "https://hooks.example/?v=Doorbell|Chat|org.example.chat|Anna|wake%20up|2026-12-05T07%3A00%3A00%2B01%3A00",
            call.url,
        )
    }

    @Test
    fun `the time is the notification's, not the moment of sending, in the phone's zone with its offset`() {
        val hook = RuleAction.Webhook(url = "https://hooks.example/", body = "{time}")
        fun sent(instant: String) = prepare(hook, event.copy(time = at(instant))).body
        assertEquals("2026-12-05T07:00:00+01:00", sent("2026-12-05T06:00:00Z"))
        assertEquals("2026-07-01T07:00:00+02:00", sent("2026-07-01T05:00:00Z"))
        assertEquals("2027-01-01T00:30:15+01:00", sent("2026-12-31T23:30:15.999Z"))

        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        assertEquals("2026-12-05T06:00:00Z", sent("2026-12-05T06:00:00Z"))
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        assertEquals("2026-12-05T11:30:00+05:30", sent("2026-12-05T06:00:00Z"))
    }

    @Test
    fun `the time reads the same whatever the phone's language`() {
        for (tag in listOf("ar-EG", "th-TH-u-nu-thai", "ja-JP-u-ca-japanese", "fa-IR")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertEquals(tag, "2026-12-05T07:00:00+01:00", prepare(RuleAction.Webhook(url = "https://x.example/", body = "{time}")).body)
        }
    }

    @Test
    fun `in the URL a value is encoded, the URL as written stays`() {
        val e = event.copy(title = "a b&c=d#e/f?g%h+i", text = "Grüße 😀\nzwei")
        val call = prepare(RuleAction.Webhook(url = "  https://hooks.example/p/a%20b?t={title}&m={text}#x  ", method = "GET"), e)
        assertEquals(
            "https://hooks.example/p/a%20b?t=a%20b%26c%3Dd%23e%2Ff%3Fg%25h%2Bi&m=Gr%C3%BC%C3%9Fe%20%F0%9F%98%80%0Azwei#x",
            call.url,
        )
    }

    @Test
    fun `a space is percent-encoded in the path as in the query, and a plus of the value stays a plus`() {
        // "+" means a space in a query only: in a path the server would read a plus
        val call = prepare(
            RuleAction.Webhook(url = "https://hooks.example/say/{title}/{text}?t={title}", method = "GET"),
            event.copy(title = "Anna Beispiel", text = "1 + 1"),
        )
        assertEquals("https://hooks.example/say/Anna%20Beispiel/1%20%2B%201?t=Anna%20Beispiel", call.url)
    }

    @Test
    fun `what a notification says is never read as a placeholder or a pattern`() {
        val tricky = "{rule} {time} \$1 \${text} \\n \\"
        val call = prepare(
            RuleAction.Webhook(url = "https://hooks.example/?t={title}", headers = "X-Title: {title}", body = "{title}"),
            event.copy(title = tricky),
        )
        assertEquals(tricky, call.header("X-Title"))
        assertEquals(tricky, call.body)
        assertEquals("https://hooks.example/?t=%7Brule%7D%20%7Btime%7D%20%241%20%24%7Btext%7D%20%5Cn%20%5C", call.url)
    }

    @Test
    fun `what is no placeholder stays as written`() {
        val template = "{Title} {TEXT} {sender} { title } {} title {{app}}"
        val call = prepare(RuleAction.Webhook(url = "https://hooks.example/", body = template))
        assertEquals("{Title} {TEXT} {sender} { title } {} title {Chat}", call.body)
    }

    @Test
    fun `an empty value leaves nothing behind`() {
        val call = prepare(
            RuleAction.Webhook(url = "https://hooks.example/?t={title}&x=1", headers = "X-Title: [{title}]", body = "[{title}]"),
            event.copy(title = ""),
        )
        assertEquals("https://hooks.example/?t=&x=1", call.url)
        assertEquals("[]", call.header("X-Title"))
        assertEquals("[]", call.body)
    }

    // --------------------------------------------------- headers and methods --

    @Test
    fun `a line break in a notification cannot add a header`() {
        val call = prepare(
            RuleAction.Webhook(url = "https://hooks.example/", method = "GET", headers = "X-Title: {title}"),
            event.copy(title = "hi\r\nAuthorization: Bearer other\rX: y"),
        )
        assertEquals(listOf("X-Title" to "hi  Authorization: Bearer other X: y"), call.headers)
    }

    @Test
    fun `header lines are trimmed, colons in a value kept, and the last of a name wins`() {
        val headers = "  X-A  :  one  \n\nX-Url: http://host:80/p\n: no name\nno colon\n   \r\nX-Empty:\nX-A: two"
        val call = prepare(RuleAction.Webhook(url = "https://hooks.example/", method = "GET", headers = headers))
        assertEquals(listOf("X-A" to "two", "X-Url" to "http://host:80/p", "X-Empty" to ""), call.headers)
    }

    @Test
    fun `GET and PUT as chosen, anything else is a POST, and only a GET has no body`() {
        fun sent(method: String) = prepare(RuleAction.Webhook(url = "https://hooks.example/", method = method, body = "x"))
        assertEquals("PUT" to "x", sent("put").let { it.method to it.body })
        assertEquals("GET" to null, sent("Get").let { it.method to it.body })
        for (other in listOf("", "DELETE", "PATCH", "post ")) {
            assertEquals(other, "POST" to "x", sent(other).let { it.method to it.body })
        }
    }

    @Test
    fun `each call is one of its own`() {
        val hook = RuleAction.Webhook(url = "https://hooks.example/")
        assertNotEquals(prepare(hook).id, prepare(hook).id)
    }

    // ----------------------------------------------------- what a server gets --

    private class Received(val line: String, val headers: Map<String, String>, val body: ByteArray)

    /** A server on this PC for one request, answering [status] with [headers]; [send] gets its address. */
    private fun serve(status: String, vararg headers: String, send: (base: String) -> Attempt): Pair<Received, Attempt> {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val received = CompletableFuture<Received>()
            thread(isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val request = read(socket.getInputStream())
                        val answer = listOf("HTTP/1.1 $status", *headers, "Content-Length: 0", "Connection: close")
                        socket.getOutputStream().write((answer.joinToString("\r\n") + "\r\n\r\n").toByteArray())
                        socket.getOutputStream().flush()
                        received.complete(request)
                    }
                } catch (e: Exception) {
                    received.completeExceptionally(e)
                }
            }
            val attempt = send("http://127.0.0.1:${server.localPort}")
            return received.get(10, TimeUnit.SECONDS) to attempt
        }
    }

    private fun read(input: InputStream): Received {
        val head = ByteArrayOutputStream()
        while (!head.toString("ISO-8859-1").endsWith("\r\n\r\n")) {
            val b = input.read()
            check(b >= 0) { "the request ended in its head" }
            head.write(b)
        }
        val lines = head.toString("ISO-8859-1").trimEnd().split("\r\n")
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var got = 0
        while (got < body.size) {
            val n = input.read(body, got, body.size - got)
            check(n >= 0) { "the request ended in its body" }
            got += n
        }
        return Received(lines.first(), headers, body)
    }

    @Test
    fun `a POST arrives with its path, query, headers and body in UTF-8`() {
        val e = event.copy(title = "Jörg M", text = "Grüße \"hi\" 😀")
        var call: PendingCall? = null
        val (got, attempt) = serve("204 No Content") { base ->
            val hook = RuleAction.Webhook(url = "$base/hook/{app}?t={title}", headers = "X-Token: abc")
            WebhookQueue.attempt(prepare(hook, e).also { call = it })
        }

        assertEquals("POST /hook/Chat?t=J%C3%B6rg%20M HTTP/1.1", got.line)
        assertEquals("abc", got.headers["x-token"])
        assertEquals("application/json; charset=utf-8", got.headers["content-type"])
        assertTrue(got.headers["user-agent"], got.headers.getValue("user-agent").startsWith("WakeOnNoti/"))
        // the length in bytes, not in characters
        assertEquals(call!!.body!!.toByteArray(Charsets.UTF_8).size.toString(), got.headers["content-length"])
        val sent = JSONObject(String(got.body, Charsets.UTF_8))
        assertEquals("Grüße \"hi\" 😀", sent.getString("text"))
        assertEquals("Jörg M", sent.getString("title"))
        assertEquals("2026-12-05T07:00:00+01:00", sent.getString("time"))
        assertEquals(204, attempt.code)
        assertEquals(Delivery.Verdict.DELIVERED, attempt.verdict)
    }

    @Test
    fun `a value with spaces arrives percent-encoded in the path`() {
        val (got, _) = serve("200 OK") { base ->
            val hook = RuleAction.Webhook(url = "$base/say/{text}", method = "GET")
            WebhookQueue.attempt(prepare(hook))
        }

        assertEquals("GET /say/wake%20up HTTP/1.1", got.line)
    }

    @Test
    fun `a PUT arrives as one, with the rule's own Content-Type`() {
        val (got, _) = serve("200 OK") { base ->
            val hook = RuleAction.Webhook(url = "$base/state", method = "PUT", headers = "Content-Type: text/markdown", body = "**{title}**")
            WebhookQueue.attempt(prepare(hook))
        }

        assertEquals("PUT /state HTTP/1.1", got.line)
        assertEquals("text/markdown", got.headers["content-type"])
        assertEquals("**Anna**", String(got.body, Charsets.UTF_8))
    }

    @Test
    fun `a GET arrives without a body or a Content-Type`() {
        val (got, attempt) = serve("200 OK") { base ->
            WebhookQueue.attempt(prepare(RuleAction.Webhook(url = "$base/send?text={app}:+{text}", method = "GET")))
        }

        assertEquals("GET /send?text=Chat:+wake%20up HTTP/1.1", got.line)
        assertNull(got.headers["content-type"])
        assertEquals(0, got.body.size)
        assertEquals(200, attempt.code)
    }

    @Test
    fun `the server's status and Retry-After come back with the attempt`() {
        val (_, attempt) = serve("503 Service Unavailable", "Retry-After: 7") { base ->
            WebhookQueue.attempt(prepare(RuleAction.Webhook(url = "$base/")))
        }

        assertEquals(503, attempt.code)
        assertEquals("7", attempt.retryAfter)
        assertEquals("HTTP 503", attempt.result)
        assertEquals(Delivery.Verdict.RETRY, attempt.verdict)
    }

    @Test
    fun `no server is an attempt to repeat, and what it says shows no path`() {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }  // closed again: nothing listens
        val attempt = WebhookQueue.attempt(prepare(RuleAction.Webhook(url = "http://127.0.0.1:$port/SECRET?token=SECRET")))

        assertNull(attempt.code)
        assertEquals(Delivery.Verdict.RETRY, attempt.verdict)
        assertFalse(attempt.result, attempt.result.contains("SECRET"))
    }

    @Test
    fun `an address that can never work does not throw, and is given up`() {
        for (url in listOf("", "hooks.example/SECRET", "ftp://127.0.0.1/SECRET")) {
            val attempt = WebhookQueue.attempt(prepare(RuleAction.Webhook(url = url)))
            assertEquals(url, Delivery.Verdict.GIVE_UP, attempt.verdict)
            assertFalse(attempt.result, attempt.result.contains("SECRET"))
        }
    }
}
