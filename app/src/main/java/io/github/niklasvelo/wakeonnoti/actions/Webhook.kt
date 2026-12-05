package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object Webhook {
    val METHODS = listOf("POST", "GET", "PUT")
    const val PLACEHOLDERS = "{rule} {app} {package} {title} {text} {time}"

    private val pool = Executors.newFixedThreadPool(2)
    private val placeholder = Regex("\\{(rule|app|package|title|text|time)\\}")

    fun send(a: RuleAction.Webhook, rule: String, e: NotiEvent, onResult: ((String) -> Unit)? = null) {
        pool.execute {
            val vars = mapOf(
                "rule" to rule, "app" to e.appName, "package" to e.pkg, "title" to e.title, "text" to e.text,
                "time" to SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(e.time)),
            )
            val result = try {
                call(a, vars)
            } catch (first: IOException) {
                // one retry: the phone may just be waking up from doze with no network yet
                Thread.sleep(5_000)
                runCatching { call(a, vars) }.getOrElse { "failed: ${it.message ?: it}" }
            } catch (ex: Exception) {
                "failed: ${ex.message ?: ex}"
            }
            val ok = result.startsWith("HTTP 2") || result.startsWith("HTTP 3")
            EventLog.add(if (ok) LogKind.INFO else LogKind.ERROR, "Webhook for \"$rule\": $result", a.url)
            onResult?.invoke(result)
        }
    }

    private fun call(a: RuleAction.Webhook, vars: Map<String, String>): String {
        val method = a.method.uppercase().takeIf { it in METHODS } ?: "POST"
        val url = fill(a.url.trim(), vars) { URLEncoder.encode(it, "UTF-8") }
        val headers = a.headers.lines().mapNotNull { line ->
            val parts = line.split(":", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank()) {
                parts[0].trim() to fill(parts[1].trim(), vars) { it.replace('\r', ' ').replace('\n', ' ') }
            } else null
        }.toMap().toMutableMap()
        var body: ByteArray? = null
        if (method != "GET") {
            val filled = body(a.body, vars)
            body = filled.text.toByteArray()
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                headers["Content-Type"] = filled.contentType
            }
        }
        return "HTTP ${Http.request(url, method, headers, body).code}"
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
