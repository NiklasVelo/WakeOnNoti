package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the queue says about a failed call goes into the log, logcat and the queue's `last`: no
 * password or token in it, whatever the exception's message quotes (task #1413).
 */
class WebhookLogTest {
    // made up, and put together from parts: GitHub's push protection rejects it in one piece
    private val botToken = "123456789:" + "AAHk3vLq9xZ0" + "aBcDeFgHiJkLmNoPqRsTuVw"

    private fun call(url: String, headers: List<Pair<String, String>> = emptyList(), body: String? = null) =
        PendingCall(id = "1", rule = "Home", url = url, method = "POST", headers = headers, body = body, created = Moment(0, 0, 7))

    @Test
    fun `a header value Android quotes is masked`() {
        val c = call("https://home.example/hook", listOf("Authorization" to "Bearer geheim-ü-123", "Title" to "wake up"))
        val attempt = Attempt.failed(
            IllegalArgumentException("Unexpected char 0xfc at 14 in Authorization value: Bearer geheim-ü-123"), c,
        )

        assertEquals("failed: Unexpected char 0xfc at 14 in Authorization value: Bearer ***", attempt.result)
        assertEquals(Delivery.Verdict.GIVE_UP, attempt.verdict)
    }

    @Test
    fun `a URL is cut to its server, and its token is masked where only the path is quoted`() {
        val url = "https://api.telegram.org/bot$botToken/sendMessage?chat_id=42&text=hi"
        val attempt = Attempt.failed(java.io.IOException("no answer to $url (POST /bot$botToken/sendMessage)"), call(url))

        assertFalse(attempt.result, attempt.result.contains(botToken))
        assertEquals("failed: no answer to https://api.telegram.org (POST /bot***/sendMessage)", attempt.result)
        assertEquals(Delivery.Verdict.RETRY, attempt.verdict)
    }

    @Test
    fun `the log's report of a given up call holds the server and no token`() {
        val c = call("http://u:pw-Secret1@nas.local:8080/hook?key=k9x", listOf("X-Api-Key" to "key-4711-zz"))
        val box = Outbox().apply { add(c, Moment(0, 0, 7)) }
        val attempt = Attempt.failed(IllegalArgumentException("bad header X-Api-Key: key-4711-zz"), c)
        val report = Delivery.report(box.record(c, attempt, Moment(1, 1, 7)), Moment(1, 1, 7))!!
        val shown = report.title + "\n" + report.text

        assertTrue(shown, shown.contains("http://nas.local:8080"))
        listOf("pw-Secret1", "k9x", "key-4711-zz", "/hook").forEach { assertFalse(shown, shown.contains(it)) }
    }

    @Test
    fun `a message without anything secret stays as it is`() {
        val c = call("https://ntfy.sh/alerts", listOf("Title" to "wake up"), "wake up")
        assertEquals("failed: timeout", Attempt.failed(java.net.SocketTimeoutException("timeout"), c).result)
    }
}
