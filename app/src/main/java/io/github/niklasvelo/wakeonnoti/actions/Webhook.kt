package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

object Webhook {
    val METHODS = listOf("POST", "GET", "PUT")
    const val PLACEHOLDERS = "{rule} {app} {package} {title} {text} {time}"

    private val tester = Executors.newSingleThreadExecutor()
    private val placeholder = Regex("\\{(rule|app|package|title|text|time)\\}")

    /**
     * Fires [a] for [e]. It goes into [WebhookQueue], which sends it at once and, if it does not
     * get through, again later, also after the app was closed or the phone restarted.
     */
    fun send(a: RuleAction.Webhook, rule: String, e: NotiEvent) {
        WebhookQueue.add(prepare(a, rule, e, System.currentTimeMillis()))
    }

    /** The editor's "Send test": one attempt, now, and [onResult] gets its result. Never retried. */
    fun test(a: RuleAction.Webhook, rule: String, e: NotiEvent, onResult: (String) -> Unit) {
        tester.execute {
            val call = prepare(a, rule, e, System.currentTimeMillis())
            val attempt = WebhookQueue.attempt(call)
            val ok = attempt.verdict == Delivery.Verdict.DELIVERED
            EventLog.add(if (ok) LogKind.INFO else LogKind.ERROR, "Test webhook for \"$rule\": ${attempt.result}", call.server)
            onResult(attempt.result)
        }
    }

    /** The call as it goes out, and as the queue keeps it: placeholders filled, Content-Type set. */
    internal fun prepare(a: RuleAction.Webhook, rule: String, e: NotiEvent, now: Long): PendingCall {
        val vars = mapOf(
            "rule" to rule, "app" to e.appName, "package" to e.pkg, "title" to e.title, "text" to e.text,
            "time" to SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(e.time)),
        )
        val method = a.method.uppercase().takeIf { it in METHODS } ?: "POST"
        val url = fill(a.url.trim(), vars) { URLEncoder.encode(it, "UTF-8") }
        val headers = a.headers.lines().mapNotNull { line ->
            val parts = line.split(":", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank()) {
                parts[0].trim() to fill(parts[1].trim(), vars) { it.replace('\r', ' ').replace('\n', ' ') }
            } else null
        }.toMap().toMutableMap()
        var body: String? = null
        if (method != "GET") {
            val filled = body(a.body, vars)
            body = filled.text
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                headers["Content-Type"] = filled.contentType
            }
        }
        return PendingCall(
            id = UUID.randomUUID().toString(), rule = rule, url = url, method = method,
            headers = headers.toList(), body = body, created = now,
        )
    }

    internal class Body(val text: String, val contentType: String)

    /**
     * The body to send. It is JSON if the template, with a test value in every placeholder, is a
     * JSON object or array; how it starts says nothing, "{title}: {text}" is plain text. The test
     * value is a number, which is JSON both inside quotes and without them. Only the template
     * decides, so a rule sends the same type whatever the notification says.
     */
    internal fun body(template: String, vars: Map<String, String>): Body {
        val json = StrictJson.isObjectOrArray(fill(template, vars) { "0" })
        // placeholders inside a JSON body are escaped, so a quote in a message cannot break it
        return Body(
            fill(template, vars) { if (json) jsonEscape(it) else it },
            if (json) "application/json; charset=utf-8" else "text/plain; charset=utf-8",
        )
    }

    private fun fill(template: String, vars: Map<String, String>, encode: (String) -> String) =
        placeholder.replace(template) { encode(vars[it.groupValues[1]].orEmpty()) }

    private fun jsonEscape(s: String) = JSONObject.quote(s).let { it.substring(1, it.length - 1) }
}
