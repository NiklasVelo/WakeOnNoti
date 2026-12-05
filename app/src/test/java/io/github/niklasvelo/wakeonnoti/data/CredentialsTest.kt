package io.github.niklasvelo.wakeonnoti.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Webhook passwords and tokens: found where services put them, never in a log, warned about over
 * http://, and only named in config.json (Android's backup) and in exports.
 */
class CredentialsTest {
    // Made-up tokens, put together from parts: written in one piece, GitHub's push protection takes
    // them for real ones and rejects the push.
    private val botToken = "123456789:" + "AAHk3vLq9xZ0" + "aBcDeFgHiJkLmNoPqRsTuVw"
    private val telegramUrl = "https://api.telegram.org/bot$botToken/sendMessage?chat_id=-1001234567890&text={app}: {text}"
    private val discordToken = "Xy7_kQ2mZ9pL4vB8nR1t" + "W6cJ3hF0dG5sA-eU2iO7y" + "T4rE9wQ1zX8cV3bN6mL0kJ5"
    private val discordUrl = "https://discord.com/api/webhooks/123456789012345678/$discordToken"
    private val slackBase = "https://hooks.slack.com" + "/services/T00000000/B00000000"
    private val slackKey = "aB3dE5fG7hI9" + "jK1lM3nO5pQ7"
    private val homeAssistantKey = "-SWtMa5xCK4D" + "GqUJR3xMBhWj"
    private val pushoverUser = "uQiRzpo4DXghDmr" + "9QzzfQu27cmVRsG"
    private val basicAuth = "dXNlcj" + "pwYXNz"

    private fun hook(url: String, headers: String = "", body: String = "", method: String = "POST") =
        RuleAction.Webhook(url = url, method = method, headers = headers, body = body)

    // -------------------------------------------------------------- masking --

    @Test
    fun `a Telegram bot token is masked in the URL, chat and placeholders stay`() {
        assertEquals(
            "https://api.telegram.org/bot***/sendMessage?chat_id=-1001234567890&text={app}: {text}",
            Credentials.maskUrl(telegramUrl),
        )
    }

    @Test
    fun `user and password in the URL - the password goes, the user stays`() {
        assertEquals("https://max:***@nas.local:8080/hook", Credentials.maskUrl("https://max:geheim123@nas.local:8080/hook"))
        // a user name alone is mostly the token itself
        assertEquals("https://***@api.example.com/x", Credentials.maskUrl("https://" + "sk_" + "live_abc@api.example.com/x"))
    }

    @Test
    fun `query values named like a credential are masked, others stay`() {
        assertEquals(
            "https://gotify.example/message?token=***&title=Hi&priority=5",
            Credentials.maskUrl("https://gotify.example/message?token=AbCdEf.GhIj-12&title=Hi&priority=5"),
        )
        assertEquals(
            "https://x.example/hook?api_key=***&apiKey=***&password=***&code=***&country_code=DE",
            Credentials.maskUrl("https://x.example/hook?api_key=k1&apiKey=k2&password=hunter2&code=az&country_code=DE"),
        )
    }

    @Test
    fun `webhook keys in the path are masked - Discord, Slack, Home Assistant, IFTTT`() {
        assertEquals("https://discord.com/api/webhooks/123456789012345678/***", Credentials.maskUrl(discordUrl))
        assertEquals("$slackBase/***", Credentials.maskUrl("$slackBase/$slackKey"))
        assertEquals(
            "http://homeassistant.local:8123/api/webhook/***",
            Credentials.maskUrl("http://homeassistant.local:8123/api/webhook/$homeAssistantKey"),
        )
        assertEquals(
            "https://maker.ifttt.com/trigger/door/with/key/***",
            Credentials.maskUrl("https://maker.ifttt.com/trigger/door/with/key/mysecretkey"),
        )
    }

    @Test
    fun `an ordinary URL stays as it is`() {
        listOf(
            "https://ntfy.sh/my-topic",
            "https://ntfy.sh/phone-alerts-2024",
            "https://example.org/api/v1/notifications1234567?since=2024-12-05T10:00:00Z",
            "https://home.example/api/notify",
            "https://example.org/{rule}/{title}?text={text}",
            "",
            "not a url",
        ).forEach { assertEquals(it, Credentials.maskUrl(it)) }
    }

    @Test
    fun `an error message loses the URL's token and any header value it quotes`() {
        val a = hook(telegramUrl, headers = "X-Api-Key: k-77Hq2zLw\nTitle: {title}")
        val message = "failed: Unexpected char 0x0a at 3 in X-Api-Key value: k-77Hq2zLw; no protocol: $telegramUrl"
        val shown = Credentials.scrub(message, a)

        assertFalse(shown, shown.contains(botToken))
        assertFalse(shown, shown.contains("k-77Hq2zLw"))
        assertTrue(shown, shown.contains("X-Api-Key value: ***"))
        assertEquals("HTTP 200", Credentials.scrub("HTTP 200", a))
    }

    @Test
    fun `old log entries - every URL in a text is masked`() {
        assertEquals(
            "Webhook for \"Tg\": failed: Unable to resolve https://api.telegram.org/bot***/sendMessage",
            Credentials.maskUrlsIn("Webhook for \"Tg\": failed: Unable to resolve https://api.telegram.org/bot$botToken/sendMessage"),
        )
        assertEquals("Webhook for \"x\": HTTP 200", Credentials.maskUrlsIn("Webhook for \"x\": HTTP 200"))
    }

    // ------------------------------------------- log entries of 0.4.1 and older --

    /** As Webhook.send wrote it up to 0.4.1: `EventLog.add(kind, "Webhook for \"$rule\": $result", a.url)`. */
    private fun oldEntry(result: String, url: String) = LogEntry(1, LogKind.ERROR, "Webhook for \"Tg\": $result", text = url)

    @Test
    fun `an old entry has the whole URL as its text, which is masked`() {
        val masked = Credentials.maskOldEntry(oldEntry("HTTP 401", telegramUrl))

        assertEquals("Webhook for \"Tg\": HTTP 401", masked.title)
        assertEquals("https://api.telegram.org/bot***/sendMessage?chat_id=-1001234567890&text={app}: {text}", masked.text)
    }

    @Test
    fun `an old result that quotes the URL is masked too, with or without a scheme`() {
        val whole = Credentials.maskOldEntry(oldEntry("failed: unexpected end of stream on $discordUrl", discordUrl))
        val bare = "api.telegram.org/bot$botToken/send"
        val noScheme = Credentials.maskOldEntry(oldEntry("failed: no protocol: $bare", bare))

        listOf(whole.title, whole.text).forEach { assertFalse(it, it.contains(discordToken)) }
        assertEquals("Webhook for \"Tg\": failed: no protocol: api.telegram.org/bot***/send", noScheme.title)
        assertEquals("api.telegram.org/bot***/send", noScheme.text)
    }

    @Test
    fun `entries written since, and all others, stay as they are`() {
        listOf(
            oldEntry("HTTP 200", "https://ntfy.sh"),
            oldEntry("HTTP 503, will retry", "http://nas.local:8080\nTried again with growing pauses for up to 24 hours."),
            oldEntry("failed: timeout", "(no valid URL)"),
            LogEntry(1, LogKind.ERROR, "Webhook for \"a@b\" dropped: 100 newer ones were waiting", "“a@b” to https://ntfy.sh: not tried yet"),
            LogEntry(1, LogKind.ERROR, "Webhook for \"Tg\": not sent, its password or token is missing", "Replace each {secret:…} with it."),
            // what a notification said is the user's, not a webhook's
            LogEntry(1, LogKind.NOTIFICATION, "Mail: link", "https://x.example/reset?token=abc123", "com.mail"),
        ).forEach { assertEquals(it, Credentials.maskOldEntry(it)) }
    }

    // ---------------------------------------------------------- what counts --

    @Test
    fun `names that carry a credential`() {
        listOf(
            "Authorization", "Proxy-Authorization", "X-Api-Key", "apiKey", "APIKEY", "api_key", "X-AutoAI-Token",
            "access_token", "token", "Password", "Passwort", "passwd", "pwd", "secret", "client_secret", "Cookie",
            "X-Hub-Signature-256", "X-Gotify-Key", "code", "sig", "auth",
        ).forEach { assertTrue(it, Credentials.isSecretName(it)) }
        listOf(
            "Title", "Priority", "Tags", "Content-Type", "keywords", "author", "chat_id", "text", "country_code",
            "monkey", "user", "", "-",
        ).forEach { assertFalse(it, Credentials.isSecretName(it)) }
    }

    @Test
    fun `generated values count, written ones do not`() {
        listOf(
            slackKey, "123e4567-e89b-12d3-a456-426614174000", homeAssistantKey,
            pushoverUser, discordToken,
        ).forEach { assertTrue(it, Credentials.looksLikeKey(it)) }
        listOf(
            "notifications1234567", "myPhoneAlerts2024", "McDonalds2024Burger", "2024-12-05T10:00:00Z",
            "-1001234567890", "sendMessage", "phone-alerts", "{text}", "short1A", "application/json",
            basicAuth,
        ).forEach { assertFalse(it, Credentials.looksLikeKey(it)) }
    }

    @Test
    fun `headers - the value after the scheme, and only of credential headers`() {
        val headers = "Authorization: Bearer abc.def-123\nTitle: {title}\nX-Api-Key:  k1  \r\nPriority: high"
        val found = Credentials.inHeaders(headers).map { headers.substring(it.range) }
        assertEquals(listOf("abc.def-123", "k1"), found)
        // only placeholders: filled from the notification, nothing to hide
        assertTrue(Credentials.inHeaders("Authorization: Bearer {text}").isEmpty())
    }

    @Test
    fun `body - JSON and form values named like a credential, and generated ones`() {
        val body = """{"token": "azGdj3k9", "user": "$pushoverUser", "message": "{text}", "chat_id": "-100123"}"""
        assertEquals(
            listOf("azGdj3k9", pushoverUser),
            Credentials.inBody(body).map { body.substring(it.range) },
        )
        val form = "token=azGdj3k9&user=me&message={text}"
        assertEquals(listOf("azGdj3k9"), Credentials.inBody(form).map { form.substring(it.range) })
        assertTrue(Credentials.inBody(RuleAction.Webhook.DEFAULT_BODY).isEmpty())
    }

    @Test
    fun `a long body is read to its end, whatever its length and escapes`() {
        for (value in listOf("a".repeat(200_000), "line\\n".repeat(50_000))) {
            val body = """{"message": "$value", "token": "abc"}"""
            assertEquals(listOf("abc"), Credentials.inBody(body).map { body.substring(it.range) })
        }
    }

    // ------------------------------------------------------------- http:// --

    @Test
    fun `plain http is told from https`() {
        assertTrue(Credentials.isPlainHttp("http://192.168.1.5/hook"))
        assertTrue(Credentials.isPlainHttp("  HTTP://Example.org"))
        assertFalse(Credentials.isPlainHttp("https://example.org"))
        assertFalse(Credentials.isPlainHttp("httpx://example.org"))
        assertFalse(Credentials.isPlainHttp(""))
    }

    @Test
    fun `a credential over http is named, wherever it is`() {
        assertEquals(
            listOf("the “Authorization” header"),
            Credentials.inClear(hook("http://10.0.2.2:18485/api/notify", headers = "Authorization: Basic $basicAuth")),
        )
        assertEquals(listOf("the “X-AutoAI-Token” header"), Credentials.inClear(hook("http://10.0.2.2:18485/api/notify", headers = "X-AutoAI-Token: e2e-notify-token")))
        assertEquals(listOf("the password in the URL"), Credentials.inClear(hook("http://max:geheim@nas.local/hook")))
        assertEquals(listOf("the bot token in the URL"), Credentials.inClear(hook(telegramUrl.replace("https", "http"), method = "GET")))
        assertEquals(listOf("“password” in the body"), Credentials.inClear(hook("http://x.local/", body = """{"password": "pw1"}""")))
        assertEquals(
            listOf("“token” in the URL", "the “Authorization” header"),
            Credentials.inClear(hook("http://x.local/?token=t1", headers = "Authorization: Bearer b1")),
        )
    }

    @Test
    fun `no warning over https, without credentials, or for the body of a GET`() {
        assertTrue(Credentials.inClear(hook(telegramUrl, headers = "Authorization: Bearer b1")).isEmpty())
        assertTrue(Credentials.inClear(hook("http://ntfy.local/alerts", headers = "Title: {title}", body = "{title}: {text}")).isEmpty())
        assertTrue(Credentials.inClear(hook("http://x.local/", body = """{"password": "pw1"}""", method = "GET")).isEmpty())
    }

    @Test
    fun `a token still to be entered warns too, once it would go over http`() {
        val a = hook("http://x.local/hook", headers = "Authorization: Bearer {secret:abc123}")
        assertEquals(listOf("the “Authorization” header"), Credentials.inClear(a))
        assertEquals(listOf("a token in the URL"), Credentials.inClear(hook("http://x.local/bot{secret:abc123}/send")))
    }

    // ------------------------------------------------- config.json and exports --

    private val telegram = Rule(id = "t", name = "Telegram", actions = listOf(hook(telegramUrl, method = "GET")))
    private val home = Rule(
        id = "h", name = "Home",
        actions = listOf(
            RuleAction.Alarm(),
            hook("https://u:pw-Secret1@home.example/hook?key=k9", headers = "Authorization: Bearer abc.def-123", body = """{"token": "azGdj3k9", "text": "{text}"}"""),
        ),
    )
    private val config = Config(listOf(telegram, home, Rule(id = "d", name = "Door")), Settings(keepAlive = true))
    private val secrets = listOf(botToken, "pw-Secret1", "k9", "abc.def-123", "azGdj3k9")

    private fun counter(): () -> String {
        var n = 0
        return { "id${++n}" }
    }

    @Test
    fun `split names every password and token and keeps everything else`() {
        val (stored, used) = Credentials.split(config, emptyMap(), counter())
        val text = stored.toJson().toString()

        secrets.forEach { assertFalse(it, text.contains(it)) }
        assertEquals(secrets.toSet(), used.values.toSet())
        val h = stored.rules[1].actions[1] as RuleAction.Webhook
        assertEquals("https://u:{secret:id2}@home.example/hook?key={secret:id3}", h.url)
        assertEquals("Authorization: Bearer {secret:id4}", h.headers)
        assertEquals("""{"token": "{secret:id5}", "text": "{text}"}""", h.body)
        assertEquals(config.settings, stored.settings)
        assertEquals(config.rules[2], stored.rules[2])
        assertEquals(config.rules[1].actions[0], stored.rules[1].actions[0])
    }

    @Test
    fun `reveal puts back exactly what split took`() {
        val (stored, used) = Credentials.split(config, emptyMap())
        assertEquals(config, Credentials.reveal(stored, used))
        assertEquals(config, Credentials.reveal(Config.fromJson(JSONObject(stored.toJson().toString())), used))
    }

    @Test
    fun `a known value keeps its marker, the same value in two places shares one`() {
        val (first, used) = Credentials.split(config, emptyMap())
        val (second, again) = Credentials.split(config, used)
        assertEquals(first, second)
        assertEquals(used, again)

        val twice = Config(listOf(telegram, telegram.copy(id = "t2")))
        assertEquals(1, Credentials.split(twice, emptyMap()).second.size)
    }

    @Test
    fun `what is split already is not split again, and holds nothing written out`() {
        val (stored, _) = Credentials.split(config, emptyMap())
        assertFalse(Credentials.inline(stored))
        assertTrue(Credentials.inline(config))
        val (again, used) = Credentials.split(stored, emptyMap())
        assertEquals(stored, again)
        assertTrue(used.isEmpty())
    }

    @Test
    fun `markers nobody fills in stay and mark the rule`() {
        val (stored, used) = Credentials.split(config, emptyMap())
        val elsewhere = Credentials.reveal(stored, emptyMap())

        assertEquals(stored, elsewhere)
        assertEquals(listOf("Telegram", "Home"), elsewhere.rules.filter { Credentials.missing(it) }.map { it.name })
        assertEquals(used.keys, Credentials.ids(stored))
        // half of them known: the rest stays missing
        val half = Credentials.reveal(stored, used.filterValues { it == botToken })
        assertFalse(Credentials.missing(half.rules[0]))
        assertTrue(Credentials.missing(half.rules[1]))
        assertFalse(Credentials.missing(config.rules[0]))
    }

    @Test
    fun `an export from a version before the vault imports, its tokens written out as they were`() {
        val export = JSONObject(
            """{"format": 1, "rules": [{"id": "t", "name": "Telegram", "actions": [{"type": "webhook",
               "url": "$telegramUrl", "method": "GET"}]}]}"""
        )
        val imported = Config.fromJson(export)
        assertEquals(telegramUrl, (imported.rules.single().actions.single() as RuleAction.Webhook).url)
        assertTrue(Credentials.inline(imported))
        assertFalse(Credentials.missing(imported.rules.single()))
    }
}
