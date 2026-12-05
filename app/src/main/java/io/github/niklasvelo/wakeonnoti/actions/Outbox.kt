package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.Credentials
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.MalformedURLException
import java.net.ProtocolException
import java.net.UnknownServiceException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * A webhook call ready to go out: what [Webhook.prepare] made of a rule and a notification. A
 * retry sends exactly this, whatever the rule says by then, and it is what the queue file holds.
 */
internal data class PendingCall(
    val id: String,
    /** The rule's name, for the log. */
    val rule: String,
    /** Placeholders filled in and URL-encoded. */
    val url: String,
    val method: String,
    /** As sent, in order, Content-Type included. */
    val headers: List<Pair<String, String>>,
    /** Null for GET. */
    val body: String?,
    /** When it was queued; [Delivery.MAX_AGE_MS] counts from here. */
    val created: Long,
    /** Attempts made so far. */
    val attempts: Int = 0,
    /** Not to be sent before this. */
    val nextAt: Long = created,
    /** The last attempt's result, like "HTTP 503", for the log. */
    val last: String = "",
) {
    /** Where it goes, without path, query or user info: all the log ever shows of the URL. */
    val server get() = Delivery.server(url)

    /**
     * [text], an error message about this call, without any password or token of its URL or headers
     * that it quotes by itself (Android names the value of a header it refuses). The body is left
     * out: no message quotes it, and it holds a whole notification.
     */
    fun mask(text: String) = Credentials.scrub(
        text, RuleAction.Webhook(url = url, headers = headers.joinToString("\n") { (k, v) -> "$k: $v" }, body = ""),
    )

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("rule", rule)
        .put("url", url)
        .put("method", method)
        .put("headers", JSONArray().also { arr -> headers.forEach { (k, v) -> arr.put(JSONArray().put(k).put(v)) } })
        .apply { if (body != null) put("body", body) }
        .put("created", created)
        .put("attempts", attempts)
        .put("nextAt", nextAt)
        .put("last", last)

    companion object {
        /** Null for anything that cannot be sent as it stands. */
        fun fromJson(o: JSONObject): PendingCall? = runCatching {
            val headers = o.optJSONArray("headers") ?: JSONArray()
            PendingCall(
                id = o.getString("id"),
                rule = o.optString("rule"),
                url = o.getString("url"),
                method = o.getString("method"),
                headers = (0 until headers.length()).map { i ->
                    headers.getJSONArray(i).let { it.getString(0) to it.getString(1) }
                },
                body = if (o.has("body") && !o.isNull("body")) o.getString("body") else null,
                created = o.getLong("created"),
                attempts = o.optInt("attempts", 0),
                nextAt = o.optLong("nextAt", o.getLong("created")),
                last = o.optString("last"),
            )
        }.getOrNull()
    }
}

/** What one attempt came to: the server's answer, or why there was none. */
internal class Attempt private constructor(
    /** The HTTP status; null when no answer came. */
    val code: Int?,
    /** The answer's Retry-After header, as sent. */
    val retryAfter: String?,
    /** Why no answer came. Holds no URL beyond its server, nor a password or token ([PendingCall.mask]). */
    val error: String?,
    /** No answer, and one may come next time (no connection, a timeout). */
    private val transient: Boolean,
    /** The answer's Location header, absolute ([Http.Response]). Not for the log as it is: [Delivery.redirectNote]. */
    val location: String? = null,
) {
    val result get() = when (code) {
        null -> "failed: $error"
        in 300..399 -> "HTTP $code redirect"
        else -> "HTTP $code"
    }

    val verdict: Delivery.Verdict
        get() = if (code != null) Delivery.verdict(code) else if (transient) Delivery.Verdict.RETRY else Delivery.Verdict.GIVE_UP

    /** The server as a whole is out of reach or overloaded: nothing else goes to it for the pause either. */
    val pausesServer get() = if (code == null) transient else code < 100 || code == 429 || code in 502..504

    companion object {
        fun answer(code: Int, retryAfter: String? = null, location: String? = null) =
            Attempt(code, retryAfter, null, false, location)

        /** [failed] for [call]: what it says holds none of the call's passwords and tokens either. */
        fun failed(e: Exception, call: PendingCall) = failed(e, call.url, call::mask)

        /**
         * An attempt that threw. Input and output errors are worth another try, all but those that
         * say the call itself is wrong: a URL that does not parse, a redirect loop. Anything else
         * (a ftp:// URL, a header Android refuses) would fail the same way again.
         */
        fun failed(e: Exception, url: String, mask: (String) -> String = { it }): Attempt {
            // first the URLs cut to their server, then what is left of a password or token
            val why = mask(Delivery.hideUrls(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName, url))
            val transient = e is IOException && e !is MalformedURLException && e !is ProtocolException &&
                e !is UnknownServiceException
            return Attempt(null, null, why, transient)
        }
    }
}

/** When to send again and when to give up. No Android in it, like [Outbox]. */
internal object Delivery {
    /** The first retry; it doubles from there. The phone may just be waking up with no network yet. */
    const val FIRST_RETRY_MS = 5_000L
    /** The longest pause between two attempts, so a server that is back gets the calls soon. */
    const val MAX_RETRY_MS = 10 * 60_000L
    /** A call not delivered by then is dropped. */
    const val MAX_AGE_MS = 24 * 60 * 60_000L
    /** The most calls that wait; a new one pushes out the oldest. */
    const val MAX_WAITING = 100

    enum class Verdict { DELIVERED, RETRY, GIVE_UP }

    /**
     * 2xx alone is delivered. 429 and 5xx are worth another try. Everything else gets the same
     * answer again: 4xx, and a redirect that was not followed (any for a POST or PUT, http to https
     * for a GET). A retry would send the same request to the same URL, whatever the rule says by
     * then, and a server may have acted on a POST before it answered with a redirect, so trying
     * again could do that over and over. Below 100: no valid answer at all.
     */
    fun verdict(code: Int): Verdict = when {
        code in 200..299 -> Verdict.DELIVERED
        code == 429 || code in 500..599 || code < 100 -> Verdict.RETRY
        else -> Verdict.GIVE_UP
    }

    /** The pause after the [failures]th failed attempt: 5 s, 10 s, 20 s, ... up to [MAX_RETRY_MS]. */
    fun backoff(failures: Int): Long =
        (FIRST_RETRY_MS shl (failures - 1).coerceIn(0, 30)).coerceAtMost(MAX_RETRY_MS)

    /** Never sooner than the server asked ([retryAfterMs]), nor sooner than the backoff. */
    fun retryDelay(failures: Int, retryAfterMs: Long?): Long =
        maxOf(backoff(failures), retryAfterMs?.coerceAtMost(MAX_AGE_MS) ?: 0L)

    /**
     * Retry-After in milliseconds from [now]: seconds, or an HTTP date (RFC 9110). Null when absent
     * or unreadable; a date in the past is 0.
     */
    fun parseRetryAfter(value: String?, now: Long): Long? {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) return null
        if (v.all { it in '0'..'9' }) return if (v.length > 9) MAX_AGE_MS else v.toLong() * 1000
        return runCatching {
            ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now
        }.getOrNull()?.coerceAtLeast(0)
    }

    private val origin = Regex("^\\s*([a-zA-Z][a-zA-Z0-9+.-]*)://(?:[^/?#]*@)?(\\[[^\\]/?#]*]|[^/?#:]*)(:[0-9]*)?")
    private val anyUrl = Regex("[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s\"'<>]+")

    /** "https://host:port" of [url], lower case; "" if it has none. */
    fun server(url: String): String {
        val m = origin.find(url) ?: return ""
        val (scheme, host, port) = m.destructured
        return if (host.isEmpty()) "" else "${scheme.lowercase()}://${host.lowercase()}$port"
    }

    /** [message] with [url], and any other URL in it, cut down to its server: paths and queries carry tokens. */
    fun hideUrls(message: String, url: String): String {
        val short = server(url).ifEmpty { "(the URL)" }
        val cut = if (url.isNotBlank()) message.replace(url.trim(), short) else message
        return anyUrl.replace(cut) { server(it.value).ifEmpty { "(a URL)" } }
    }

    /** "40 s", "12 min", "3 h 5 min". */
    fun span(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "${s / 3600} h ${s % 3600 / 60} min"
        }
    }

    /**
     * What the log says on top about a 3xx answer to [call]: where it points, so that the user can
     * put that into the rule. Null for any other attempt.
     */
    fun redirectNote(call: PendingCall, attempt: Attempt): String? {
        if (attempt.code !in 300..399) return null
        val target = attempt.location?.let { shownTarget(call, it) }
            ?: return "The server redirects, but names no address that could be shown. Check the webhook's URL."
        return "Redirects to $target\n" +
            "Not counted as delivered. If that is the right address, put it into the webhook's URL."
    }

    /**
     * [location] as the log may show it, the one case where it shows more than a server: scheme,
     * host, port and path, with passwords and tokens masked. Never user info or the query, which may
     * hold the notification's words ("?…" says there is one). Null if it names no server.
     */
    private fun shownTarget(call: PendingCall, location: String): String? {
        val end = origin.find(location)?.range?.last ?: return null
        val server = server(location).ifEmpty { return null }
        val rest = location.substring(end + 1).substringBefore('#')
        // the call's own passwords and tokens wherever the address repeats them, then what else reads like one
        val shown = Credentials.maskUrl(call.mask(server + rest.substringBefore('?')))
        return if ('?' in rest) "$shown?…" else shown
    }

    class Report(val kind: LogKind, val title: String, val text: String)

    /**
     * What the log says about an attempt: its rule, its server and its result, never the URL's
     * path or query, the headers or the body; for a redirect also where it points ([redirectNote]).
     * A call that keeps failing is reported on its first failure and once more when it gets through
     * or is given up, not on every retry.
     */
    fun report(outcome: Outbox.Outcome, now: Long): Report? {
        val call = outcome.call
        val title = "Webhook for \"${call.rule}\": ${call.last}"
        val where = call.server.ifEmpty { "(no valid URL)" }
        return when (outcome) {
            is Outbox.Outcome.Delivered -> Report(
                LogKind.INFO, title,
                when {
                    call.attempts > 1 ->
                        "$where\nGot through on attempt ${call.attempts}, ${span(now - call.created)} after the notification."
                    // it waited for a network
                    now - call.created >= 60_000 -> "$where\nSent ${span(now - call.created)} after the notification."
                    else -> where
                },
            )
            is Outbox.Outcome.Retrying -> if (call.attempts > 1) null else Report(
                LogKind.ERROR, "$title, will retry",
                "$where\nTried again with growing pauses for up to ${MAX_AGE_MS / 3_600_000} hours. " +
                    "The log says when it gets through, or when it is given up.",
            )
            is Outbox.Outcome.GaveUp -> Report(
                LogKind.ERROR, "$title, not retried",
                listOfNotNull(
                    where,
                    outcome.attempt?.let { redirectNote(call, it) },
                    "Given up on attempt ${call.attempts}.".takeIf { call.attempts > 1 },
                ).joinToString("\n"),
            )
        }
    }

    /** One log entry for calls dropped together for the same reason. */
    fun report(dropped: List<Outbox.Dropped>): List<Report> =
        dropped.groupBy { it.reason }.map { (reason, calls) ->
            val why = when (reason) {
                Outbox.Reason.EXPIRED -> "not delivered within ${MAX_AGE_MS / 3_600_000} hours"
                Outbox.Reason.FULL -> "$MAX_WAITING newer ones were waiting"
            }
            val title = if (calls.size == 1) "Webhook for \"${calls[0].call.rule}\" dropped: $why"
            else "${calls.size} webhooks dropped: $why"
            Report(LogKind.ERROR, title, calls.joinToString("\n") { d ->
                val c = d.call
                val tries = if (c.attempts == 0) "not tried yet" else "${c.attempts} attempts, last: ${c.last}"
                "“${c.rule}” to ${c.server.ifEmpty { "(no valid URL)" }}: $tries"
            })
        }
}

/**
 * The webhook calls waiting to go out, oldest first, and the servers that asked for a pause. No
 * Android in it: [WebhookQueue] keeps it in a file and does the sending.
 *
 * A call that failed waits for its own retry time. A server that failed as a whole (no
 * connection, 429, 502 to 504, or any answer with Retry-After) is paused for as long, so the
 * others for it wait too, oldest first: a dead server gets one call per pause, not all of them.
 * A 500 pauses only its own call, so one call the server chokes on does not hold up the rest.
 */
internal class Outbox(calls: List<PendingCall> = emptyList(), paused: Map<String, Long> = emptyMap()) {
    enum class Reason { EXPIRED, FULL }

    class Dropped(val call: PendingCall, val reason: Reason)

    sealed class Outcome(val call: PendingCall) {
        class Delivered(call: PendingCall) : Outcome(call)
        class Retrying(call: PendingCall, val delay: Long) : Outcome(call)
        /** [attempt]: the answer that settled it; null for a call that was dropped while being sent. */
        class GaveUp(call: PendingCall, val attempt: Attempt? = null) : Outcome(call)
    }

    private val list = calls.sortedBy { it.created }.toMutableList()
    /** Server -> no call to it before this time. */
    private val pausedUntil = paused.toMutableMap()

    init {
        tidy()
    }

    val calls: List<PendingCall> get() = list.toList()
    val size get() = list.size
    fun isEmpty() = list.isEmpty()
    fun pausedUntil(server: String): Long = pausedUntil[server] ?: 0L

    /** Queues [call] (the newest) and makes room by dropping the oldest. */
    fun add(call: PendingCall, now: Long): List<Dropped> {
        val dropped = expire(now).toMutableList()
        val at = list.indexOfFirst { it.created > call.created }
        if (at < 0) list += call else list.add(at, call)
        while (list.size > Delivery.MAX_WAITING) dropped += Dropped(list.removeAt(0), Reason.FULL)
        tidy()
        return dropped
    }

    /** Drops what has waited [Delivery.MAX_AGE_MS]. */
    fun expire(now: Long): List<Dropped> {
        val old = list.filter { now - it.created >= Delivery.MAX_AGE_MS }
        if (old.isEmpty()) return emptyList()
        list.removeAll(old)
        tidy()
        return old.map { Dropped(it, Reason.EXPIRED) }
    }

    /** The call to send now: the oldest one that is due, to a server that is not paused. */
    fun next(now: Long): PendingCall? = list.firstOrNull { it.nextAt <= now && pausedUntil(it.server) <= now }

    /** When [next] will have something; null when nothing waits. */
    fun nextWake(): Long? = list.minOfOrNull { maxOf(it.nextAt, pausedUntil(it.server)) }

    /** Takes in what an attempt of [sent] came to. */
    fun record(sent: PendingCall, attempt: Attempt, now: Long): Outcome {
        val call = sent.copy(attempts = sent.attempts + 1, last = attempt.result)
        val i = list.indexOfFirst { it.id == sent.id }
        return when (attempt.verdict) {
            Delivery.Verdict.DELIVERED -> {
                if (i >= 0) list.removeAt(i)
                pausedUntil.remove(call.server)
                tidy()
                Outcome.Delivered(call)
            }
            Delivery.Verdict.GIVE_UP -> {
                if (i >= 0) list.removeAt(i)
                tidy()
                Outcome.GaveUp(call, attempt)
            }
            // dropped while it was being sent (the queue was full): the log said so already
            Delivery.Verdict.RETRY -> if (i < 0) Outcome.GaveUp(call) else {
                val asked = Delivery.parseRetryAfter(attempt.retryAfter, now)
                val delay = Delivery.retryDelay(call.attempts, asked)
                val next = call.copy(nextAt = now + delay)
                list[i] = next
                if (attempt.pausesServer || asked != null) pausedUntil[call.server] = next.nextAt
                Outcome.Retrying(next, delay)
            }
        }
    }

    /** A pause is only kept for a server something still waits for. */
    private fun tidy() {
        val servers = list.mapTo(HashSet()) { it.server }
        pausedUntil.keys.retainAll(servers)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("format", 1)
        .put("calls", JSONArray().also { arr -> list.forEach { arr.put(it.toJson()) } })
        .put("paused", JSONObject().also { o -> pausedUntil.forEach { (k, v) -> o.put(k, v) } })

    companion object {
        /** A call that does not read is left out; the rest stay. */
        fun fromJson(o: JSONObject): Outbox {
            val calls = o.optJSONArray("calls") ?: JSONArray()
            val paused = o.optJSONObject("paused")
            return Outbox(
                (0 until calls.length()).mapNotNull { i -> calls.optJSONObject(i)?.let(PendingCall::fromJson) },
                paused?.keys()?.asSequence()?.associateWith { paused.optLong(it) }.orEmpty(),
            )
        }
    }
}
