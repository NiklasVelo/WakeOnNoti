package io.github.niklasvelo.wakeonnoti.data

import java.security.SecureRandom

/**
 * The passwords and tokens in a webhook, and what keeps them where they belong:
 * - in the URL: `user:password@`, a Telegram bot token, the part after a path segment like
 *   `key` or `token`, a query value named like a credential (`?token=`, `?api_key=`);
 * - in the headers: the value of `Authorization` (after its scheme, `Bearer`, `Basic`, ...) and of
 *   any header named like a credential (`X-Api-Key`, `X-AutoAI-Token`);
 * - in the body: a JSON string or a form value named like one (`"password": "..."`, `token=...`);
 * - anywhere in these: a value that looks generated (long, letters and digits mixed often), as
 *   Discord's, Slack's or Home Assistant's webhook keys do. Placeholders (`{text}`) never count.
 *
 * What it is used for:
 * - the editor warns when one of them would go over plain http:// ([inClear]);
 * - no log gets them ([maskUrl], [scrub], [maskUrlsIn]);
 * - config.json - and so Android's backup - and exports only name them by a marker ([split]); the
 *   values stay in a file of their own on this phone, which only [ConfigKeeper] reads ([reveal]).
 *   A marker no value fills in is a password or token to enter again ([missing]).
 *
 * No Android in here, so that tests reach it.
 */
object Credentials {
    /** What logs show in place of a password or token. */
    const val MASK = "***"

    /** What stands in config.json and exports in place of a password or token: `{secret:<id>}`. */
    private val marker = Regex("""\{secret:([a-z0-9]{1,32})\}""")

    /** A password or token in a text: where it is, and what a warning calls it. */
    class Found(val range: IntRange, val what: String)

    // ------------------------------------------------------------------ finding them --

    /** The rule's placeholders, and any other word in braces: filled in from the notification, never a secret. */
    private val placeholder = Regex("""\{[a-z]+\}""")

    /** Not blank and not only placeholders. */
    private fun isValue(value: String) = value.replace(placeholder, "").isNotBlank()

    /** In a name, anywhere: "X-AutoAI-Token", "access_token", "apikey", "Passwort". */
    private val nameParts = listOf("token", "secret", "passw", "apikey", "credential", "signature", "cookie")
    /** In a name as a word of its own: "X-Api-Key" but not "keywords", "auth" but not "author". */
    private val nameWords = setOf("key", "auth", "authorization", "pass", "pwd", "pin", "session", "sessionid", "bearer", "jwt", "hmac")
    /** Only as the whole name: "code" (Azure Functions) but not "country_code". */
    private val nameExact = setOf("code", "sig")
    private val word = Regex("""[A-Z]?[a-z]+|[A-Z]+(?![a-z])|[0-9]+""")

    /** Whether a header, query parameter or JSON field of this name carries a credential. */
    fun isSecretName(name: String): Boolean {
        val flat = name.lowercase().filter { it.isLetterOrDigit() }
        if (flat.isEmpty()) return false
        if (nameParts.any { it in flat } || flat in nameExact) return true
        return word.findAll(name).any { it.value.lowercase() in nameWords }
    }

    private val keyChars = Regex("""[A-Za-z0-9._~+/=:%-]+""")

    /**
     * A value that looks generated, not written: at least 12 letters and digits, both of them, and
     * changing between digits, capitals and small letters at least every third character - or, with
     * 16 and more, hexadecimal (UUIDs, hashes), whose few letters change less often. Words with a
     * number ("notifications2024", "myPhoneAlerts2024") and dates do not.
     */
    fun looksLikeKey(value: String): Boolean {
        if (!keyChars.matches(value)) return false
        var digits = 0
        var letters = 0
        var switches = 0
        var hex = true
        var last = -1
        for (c in value) {
            val kind = when (c) {
                in '0'..'9' -> 0
                in 'A'..'Z' -> 1
                in 'a'..'z' -> 2
                else -> continue
            }
            if (kind == 0) digits++ else letters++
            if (kind != 0 && c.lowercaseChar() !in 'a'..'f') hex = false
            if (last >= 0 && kind != last) switches++
            last = kind
        }
        val n = digits + letters
        return n >= 12 && digits > 0 && letters > 0 && (switches * 3 >= n || (hex && n >= 16))
    }

    private val scheme = Regex("""^\s*[A-Za-z][A-Za-z0-9+.-]*://""")
    private val pathSegment = Regex("""[^/]+""")
    private val queryPair = Regex("""[^&]+""")
    /** "bot123456:AA..." - the token is what follows "bot". */
    private val telegram = Regex("""^(?:bot)?(\d{3,}:[A-Za-z0-9_-]{20,})$""")

    /** The passwords and tokens in a webhook URL. */
    fun inUrl(url: String): List<Found> {
        val out = mutableListOf<Found>()
        val start = scheme.find(url)?.range?.last?.plus(1) ?: 0
        val hostEnd = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        // user:password@host; a user name alone ("https://TOKEN@host") is often the token itself
        val at = url.substring(start, hostEnd).lastIndexOf('@').let { if (it < 0) -1 else start + it }
        if (at > start) {
            val colon = url.indexOf(':', start).takeIf { it in start until at }
            val range = if (colon != null && colon + 1 < at) colon + 1 until at else start until (colon ?: at)
            out += Found(range, "the password in the URL")
        }
        val pathEnd = url.indexOfAny(charArrayOf('?', '#'), hostEnd).let { if (it < 0) url.length else it }
        var previous = ""
        for (m in pathSegment.findAll(url.substring(hostEnd, pathEnd))) {
            val s = m.value
            val bot = telegram.find(s)
            val range = m.range.first + hostEnd..m.range.last + hostEnd
            when {
                bot != null -> {
                    val r = bot.groups[1]!!.range
                    out += Found(range.first + r.first..range.first + r.last, "the bot token in the URL")
                }
                // "/with/key/<key>", "/token/<token>": a word, not a value that happens to read so
                previous.all { it.isLetter() || it == '_' || it == '-' } && isSecretName(previous) && isValue(s) ->
                    out += Found(range, "the key in the URL")
                looksLikeKey(s) -> out += Found(range, "the key in the URL")
            }
            previous = s
        }
        if (pathEnd < url.length && url[pathEnd] == '?') {
            val queryEnd = url.indexOf('#', pathEnd).let { if (it < 0) url.length else it }
            for (m in queryPair.findAll(url.substring(pathEnd + 1, queryEnd))) {
                val eq = m.value.indexOf('=')
                if (eq <= 0 || eq == m.value.length - 1) continue
                val name = m.value.substring(0, eq)
                val value = m.value.substring(eq + 1)
                val from = pathEnd + 1 + m.range.first + eq + 1
                val range = from until from + value.length
                when {
                    isSecretName(name) && isValue(value) -> out += Found(range, "“$name” in the URL")
                    looksLikeKey(value) -> out += Found(range, "the key in the URL")
                }
            }
        }
        return out
    }

    /** Words before the credential in an Authorization value: "Bearer abc" hides only "abc". */
    private val authSchemes = setOf("bearer", "basic", "token", "bot", "digest", "apikey", "key", "oauth", "negotiate", "ntlm", "splunk")
    private val firstWord = Regex("""^([A-Za-z][A-Za-z0-9_-]{1,15})\s+(?=\S)""")

    /** The passwords and tokens in the headers, one "Name: value" per line, as the webhook reads them. */
    fun inHeaders(headers: String): List<Found> {
        val out = mutableListOf<Found>()
        var offset = 0
        for (line in headers.split('\n')) {
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).isNotBlank()) {
                val name = line.substring(0, colon).trim()
                var from = colon + 1
                while (from < line.length && line[from].isWhitespace()) from++
                var to = line.length
                while (to > from && line[to - 1].isWhitespace()) to--
                val value = line.substring(from, to)
                if (value.isNotEmpty()) {
                    if (isSecretName(name)) {
                        val w = firstWord.find(value)
                        val skip = if (w != null && w.groupValues[1].lowercase() in authSchemes) w.range.last + 1 else 0
                        if (isValue(value.substring(skip))) out += Found(offset + from + skip until offset + to, "the “$name” header")
                    } else if (looksLikeKey(value)) {
                        out += Found(offset + from until offset + to, "the key in the “$name” header")
                    }
                }
            }
            offset += line.length + 1
        }
        return out
    }

    // the value without recursion per character: a long one would overflow the stack
    private val jsonPair = Regex(""""((?:[^"\\]|\\.){1,64})"\s*:\s*"([^"\\]*+(?:\\.[^"\\]*+)*+)"""")
    private val formPair = Regex("""(?:^|[&?\s])([A-Za-z0-9_.\[\]-]+)=([^&\s"]+)""")

    /** The passwords and tokens in a body: JSON string values and form values. */
    fun inBody(body: String): List<Found> {
        val out = mutableListOf<Found>()
        for (pattern in listOf(jsonPair, formPair)) {
            for (m in pattern.findAll(body)) {
                val name = m.groupValues[1]
                val value = m.groups[2] ?: continue
                if (value.value.isEmpty()) continue
                when {
                    isSecretName(name) && isValue(value.value) -> out += Found(value.range, "“$name” in the body")
                    looksLikeKey(value.value) -> out += Found(value.range, "a key in the body")
                }
            }
        }
        return out
    }

    /** In order, no two overlapping, none empty, and with [markers] false none that touches a marker. */
    private fun tidy(text: String, found: List<Found>, markers: Boolean = false): List<Found> {
        val taken = if (markers) emptyList() else marker.findAll(text).map { it.range }.toList()
        val out = mutableListOf<Found>()
        for (f in found.filter { !it.range.isEmpty() }.sortedBy { it.range.first }) {
            if (taken.any { it.first <= f.range.last && f.range.first <= it.last }) continue
            if (out.any { it.range.first <= f.range.last && f.range.first <= it.range.last }) continue
            out += f
        }
        return out
    }

    private fun replace(text: String, found: List<Found>, with: (String) -> String): String {
        if (found.isEmpty()) return text
        val sb = StringBuilder()
        var at = 0
        for (f in found) {
            sb.append(text, at, f.range.first).append(with(text.substring(f.range)))
            at = f.range.last + 1
        }
        return sb.append(text, at, text.length).toString()
    }

    // ------------------------------------------------------ http:// (the editor's warning) --

    fun isPlainHttp(url: String) = url.trim().startsWith("http://", ignoreCase = true)

    /**
     * What [a] would send over plain http:// that is a password or token, as a warning names it;
     * empty for https:// or a webhook without any. A marker still to be filled in counts: once it
     * is, it goes the same way.
     */
    fun inClear(a: RuleAction.Webhook): List<String> {
        if (!isPlainHttp(a.url)) return emptyList()
        fun part(text: String, found: List<Found>, where: String): List<String> {
            val named = tidy(text, found, markers = true).map { it.what }
            return named.ifEmpty { listOfNotNull("a token $where".takeIf { marker.containsMatchIn(text) }) }
        }
        val body = if (a.method.uppercase() != "GET") part(a.body, inBody(a.body), "in the body") else emptyList()
        return (part(a.url, inUrl(a.url), "in the URL") + part(a.headers, inHeaders(a.headers), "in the headers") + body).distinct()
    }

    // ----------------------------------------------------------------- logs --

    /** [url] fit for a log: every password and token in it, and any marker, as [MASK]. */
    fun maskUrl(url: String): String = marker.replace(replace(url, tidy(url, inUrl(url))) { MASK }, MASK)

    private val urlInText = Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>]+""")

    /** Every URL in [text] through [maskUrl]: for messages that quote one, and for log entries written before. */
    fun maskUrlsIn(text: String): String = urlInText.replace(text) { maskUrl(it.value) }

    /**
     * A webhook's log entry as versions up to 0.4.1 wrote it: title `Webhook for "rule": result`,
     * text the rule's whole URL as typed - a Telegram bot token, a password - and a result that
     * could quote it. Entries written since have the same titles and name only the server there,
     * which stays as it is. Every other entry is left alone.
     */
    fun maskOldEntry(e: LogEntry): LogEntry {
        val result = e.title.startsWith("Webhook for \"") && ("\": HTTP " in e.title || "\": failed: " in e.title)
        if (!result) return e
        // a URL as typed is one line; newer entries may add more after the server
        if ('\n' in e.text) return e.copy(title = maskUrlsIn(e.title), text = maskUrlsIn(e.text))
        return e.copy(title = scrub(e.title, RuleAction.Webhook(url = e.text, headers = "", body = "")), text = maskUrl(e.text))
    }

    /**
     * [text] (an error message, a result) fit for a log of [a]: its passwords and tokens wherever
     * the text quotes them, and every URL in it masked.
     */
    fun scrub(text: String, a: RuleAction.Webhook): String {
        val values = (tidy(a.url, inUrl(a.url)).map { a.url.substring(it.range) } +
            tidy(a.headers, inHeaders(a.headers)).map { a.headers.substring(it.range) } +
            tidy(a.body, inBody(a.body)).map { a.body.substring(it.range) })
            .filter { it.length >= 3 }.distinct().sortedByDescending { it.length }
        var out = text
        values.forEach { out = out.replace(it, MASK) }
        return maskUrlsIn(out)
    }

    // ------------------------------------------- config.json, the backup, exports --

    /**
     * [config] as config.json and exports hold it: every password and token replaced by a marker.
     * [known] names the values already (the vault), so that a value keeps its marker from one save
     * to the next. Returns that config, and the markers it uses with their values.
     */
    fun split(config: Config, known: Map<String, String>, newId: () -> String = ::randomId): Pair<Config, Map<String, String>> {
        val idOf = HashMap<String, String>()
        known.entries.sortedByDescending { it.key }.forEach { idOf[it.value] = it.key }  // the smallest id wins
        val used = LinkedHashMap<String, String>()
        fun hide(text: String, found: List<Found>) = replace(text, tidy(text, found)) { value ->
            val id = idOf.getOrPut(value) {
                generateSequence(newId).first { it !in known && it !in used && marker.matches("{secret:$it}") }
            }
            used[id] = value
            "{secret:$id}"
        }
        return config.copy(rules = config.rules.map { r ->
            r.copy(actions = r.actions.map { a ->
                if (a is RuleAction.Webhook) {
                    a.copy(url = hide(a.url, inUrl(a.url)), headers = hide(a.headers, inHeaders(a.headers)), body = hide(a.body, inBody(a.body)))
                } else a
            })
        }) to used
    }

    /** [config] with every marker that [vault] knows filled in; the others stay. */
    fun reveal(config: Config, vault: Map<String, String>): Config {
        if (vault.isEmpty()) return config
        fun fill(text: String) = marker.replace(text) { vault[it.groupValues[1]] ?: it.value }
        return config.copy(rules = config.rules.map { r ->
            r.copy(actions = r.actions.map { a ->
                if (a is RuleAction.Webhook) a.copy(url = fill(a.url), headers = fill(a.headers), body = fill(a.body)) else a
            })
        })
    }

    private fun webhooks(config: Config) = config.rules.flatMap { r -> r.actions.filterIsInstance<RuleAction.Webhook>() }

    /** The markers [config] uses. */
    fun ids(config: Config): Set<String> = webhooks(config)
        .flatMap { a -> listOf(a.url, a.headers, a.body).flatMap { t -> marker.findAll(t).map { it.groupValues[1] } } }
        .toSet()

    /** Whether [config] still holds a password or token written out: a file from before, an old backup or export. */
    fun inline(config: Config): Boolean = webhooks(config).any { a ->
        tidy(a.url, inUrl(a.url)).isNotEmpty() || tidy(a.headers, inHeaders(a.headers)).isNotEmpty() ||
            tidy(a.body, inBody(a.body)).isNotEmpty()
    }

    /** A password or token of [a] did not come along (a backup or an export from another phone): it must not be sent. */
    fun missing(a: RuleAction.Webhook): Boolean = listOf(a.url, a.headers, a.body).any { marker.containsMatchIn(it) }

    fun missing(rule: Rule): Boolean = rule.actions.any { it is RuleAction.Webhook && missing(it) }

    private val random = SecureRandom()

    /** Ten random letters and digits: says nothing about the value it stands for. */
    private fun randomId(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return String(CharArray(10) { chars[random.nextInt(chars.length)] })
    }
}
