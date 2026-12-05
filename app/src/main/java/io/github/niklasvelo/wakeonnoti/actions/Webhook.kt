package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Credentials
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.Moment
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.data.Store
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
     * get through, again later, also after the app was closed or the phone restarted. One with a
     * password or token still to be entered is refused ([refuseMissing]) and never queued.
     */
    fun send(a: RuleAction.Webhook, rule: String, e: NotiEvent) {
        if (refuseMissing(a, "Webhook for \"$rule\"")) return
        WebhookQueue.add(prepare(a, rule, e, Store.now()))
    }

    /** The editor's "Send test": one attempt, now, and [onResult] gets its result. Never retried. */
    fun test(a: RuleAction.Webhook, rule: String, e: NotiEvent, onResult: (String) -> Unit) {
        if (refuseMissing(a, "Test webhook for \"$rule\"", onResult)) return
        tester.execute {
            val call = prepare(a, rule, e, Store.now())
            val attempt = WebhookQueue.attempt(call)
            val ok = attempt.verdict == Delivery.Verdict.DELIVERED
            val text = listOfNotNull(call.server, Delivery.redirectNote(call, attempt)).joinToString("\n")
            EventLog.add(if (ok) LogKind.INFO else LogKind.ERROR, "Test webhook for \"$rule\": ${attempt.result}", text)
            onResult(attempt.result)
        }
    }

    /**
     * A password or token of [a] did not come along with a backup or an export: sending it would
     * only show the server the marker. The log says so instead, under [title] and, as for every
     * webhook, with the server only. True: refused.
     */
    private fun refuseMissing(a: RuleAction.Webhook, title: String, onResult: ((String) -> Unit)? = null): Boolean {
        if (!Credentials.missing(a)) return false
        val result = "not sent, its password or token is missing"
        val why = "Backups and exports leave webhook passwords and tokens out. Open the rule and replace each {secret:…} with it."
        EventLog.error("$title: $result", listOf(Delivery.server(a.url), why).filter { it.isNotEmpty() }.joinToString("\n"))
        onResult?.invoke(result)
        return true
    }

    /** The call as it goes out, and as the queue keeps it: placeholders filled, Content-Type set, queued [now]. */
    internal fun prepare(a: RuleAction.Webhook, rule: String, e: NotiEvent, now: Moment): PendingCall {
        val vars = mapOf(
            "rule" to rule, "app" to e.appName, "package" to e.pkg, "title" to e.title, "text" to e.text,
            "time" to SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(e.time)),
        )
        val method = a.method.uppercase().takeIf { it in METHODS } ?: "POST"
        // a space as %20, not URLEncoder's "+": that means a space in a query only, in a path it is a
        // plus. A "+" of the value itself comes out of the encoder as %2B, so every "+" here is a space
        val url = fill(a.url.trim(), vars) { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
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
