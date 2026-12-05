package io.github.niklasvelo.wakeonnoti.actions

import io.github.niklasvelo.wakeonnoti.data.RuleAction
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebhookBodyTest {
    private val json = "application/json; charset=utf-8"
    private val plain = "text/plain; charset=utf-8"

    private val vars = mapOf(
        "rule" to "Doorbell", "app" to "Chat", "package" to "org.example.chat", "title" to "Anna",
        "text" to "She said \"wake up\"\nnow \\o/", "time" to "2026-12-05T07:00:00+01:00",
    )

    @Test
    fun `the ntfy example is plain text, as written`() {
        val body = Webhook.body("{title}: {text}", vars)

        assertEquals("Anna: She said \"wake up\"\nnow \\o/", body.text)
        assertEquals(plain, body.contentType)
    }

    @Test
    fun `a text is not JSON for starting with a brace or bracket`() {
        val templates = listOf(
            "{text}", "{title}", "{app} says {text}", "[{app}] {title}: {text}", "{title} {text}",
            "{\"a\": \"{text}\"} and more", "{\"a\": \"{text}\",}", "{a: \"{text}\"}", "[{app}",
        )

        for (template in templates) {
            assertEquals(template, plain, Webhook.body(template, vars).contentType)
        }
        assertEquals("[Chat] Anna: ${vars["text"]}", Webhook.body("[{app}] {title}: {text}", vars).text)
    }

    @Test
    fun `the default body is JSON, and a message cannot break it`() {
        val body = Webhook.body(RuleAction.Webhook.DEFAULT_BODY, vars)

        assertEquals(json, body.contentType)
        val sent = JSONObject(body.text)
        for (name in listOf("rule", "app", "title", "text", "time")) {
            assertEquals(vars[name], sent.getString(name))
        }
    }

    @Test
    fun `a JSON template over several lines, nested or an array, is JSON`() {
        val templates = listOf(
            "\n  {\n    \"content\": \"{app}: {text}\",\n    \"tags\": [\"{rule}\", 1, true, null]\n  }\n",
            "[{\"title\": \"{title}\"}]",
        )

        for (template in templates) {
            assertEquals(template, json, Webhook.body(template, vars).contentType)
        }
    }

    @Test
    fun `a placeholder may be a JSON value of its own`() {
        val body = Webhook.body(
            "{\"count\": {text}, \"list\": [{title}, \"{app}\"]}",
            vars + ("text" to "3") + ("title" to "7"),
        )

        assertEquals("{\"count\": 3, \"list\": [7, \"Chat\"]}", body.text)
        assertEquals(json, body.contentType)
    }

    @Test
    fun `an empty template is empty plain text`() {
        for (template in listOf("", "   \n")) {
            val body = Webhook.body(template, vars)

            assertEquals(template, body.text)
            assertEquals(plain, body.contentType)
        }
    }

    @Test
    fun `an empty notification text changes neither kind`() {
        val silent = vars + ("text" to "")

        val text = Webhook.body("{title}: {text}", silent)
        assertEquals("Anna: ", text.text)
        assertEquals(plain, text.contentType)
        assertEquals("", Webhook.body("{text}", silent).text)

        val inJson = Webhook.body("{\"text\": \"{text}\"}", silent)
        assertEquals("{\"text\": \"\"}", inJson.text)
        assertEquals(json, inJson.contentType)
    }

    @Test
    fun `strict JSON takes what the standard takes`() {
        val valid = listOf(
            "{}", "[]", " [ ] ", "{\"a\":{\"b\":[{}]}}", "[0, -0, 1.5, -12e3, 2E-2, 7e+1]",
            "[true, false, null]", "[\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u00e4 ä\"]",
            "\r\n\t{ \"a\" : 1 , \"b\" : 2 }\r\n",
        )

        for (text in valid) assertTrue(text, StrictJson.isObjectOrArray(text))
    }

    @Test
    fun `strict JSON takes nothing else`() {
        val invalid = listOf(
            "", " ", "0", "\"a\"", "true", "{", "[", "}", "{]", "[}", "{} {}", "[0] 0: 0", "[1,]", "[,1]",
            "[1 2]", "{\"a\":1,}", "{\"a\"}", "{\"a\":}", "{a:1}", "{'a':1}", "{1:1}", "{\"a\"=1}", "[a]",
            "[01]", "[1.]", "[.5]", "[+1]", "[1e]", "[NaN]", "[True]", "[truex]", "[\"a]", "[\"a\nb\"]",
            "[\"\t\"]", "[\"\\x\"]", "[\"\\u12\"]", "[\"\\\"]", "[1] // note", "[١]",
        )

        for (text in invalid) assertFalse(text, StrictJson.isObjectOrArray(text))
    }

    @Test
    fun `a long string does not overflow the check`() {
        assertTrue(StrictJson.isObjectOrArray("[\"" + "a\\n".repeat(100_000) + "\"]"))
    }
}
