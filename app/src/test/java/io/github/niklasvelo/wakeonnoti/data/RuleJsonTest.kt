package io.github.niklasvelo.wakeonnoti.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rule options in config.json and exports: "Skip ongoing notifications", picked contacts. */
class RuleJsonTest {
    @Test
    fun `a rule keeps the option through a save and an export`() {
        val rule = Rule(name = "Everything", skipOngoing = true)
        val config = Config(rules = listOf(rule))

        assertEquals(rule, Config.fromJson(JSONObject(config.toJson().toString())).rules.single())
    }

    @Test
    fun `off stays off`() {
        val rule = Rule(skipOngoing = false)
        assertFalse(Rule.fromJson(JSONObject(rule.toJson().toString())).skipOngoing)
    }

    @Test
    fun `a rule from before the option does not skip anything`() {
        val old = JSONObject("""{"id": "r1", "name": "Old", "keywords": ["wake"], "actions": []}""")
        assertFalse(Rule.fromJson(old).skipOngoing)
    }

    @Test
    fun `the file format stays the one older versions read`() {
        val json = Config(rules = listOf(Rule(skipOngoing = true))).toJson()
        assertEquals(1, json.getInt("format"))
        assertTrue(json.getJSONArray("rules").getJSONObject(0).getBoolean("skipOngoing"))
    }

    // ------------------------------------------------------------- contacts (0.4.0) --

    private val max = RuleContact(
        name = "Max Mustermann", altName = "Mustermann, Max",
        numbers = listOf("+49 171 1234567", "030 123456"), lookupKey = "3789i1a2b3c4d.0r12-ABCDEF",
    )

    @Test
    fun `picked contacts survive a save and an export`() {
        val rule = Rule(name = "Max calls", contacts = listOf(max, RuleContact(name = "Erika")))
        val config = Config(rules = listOf(rule))

        assertEquals(rule, Config.fromJson(JSONObject(config.toJson().toString())).rules.single())
    }

    @Test
    fun `a rule from before contacts is from anyone, and everything else stays`() {
        // a 0.3.0 config.json rule, as written then
        val old = JSONObject(
            """{"id": "r1", "name": "Old", "enabled": true, "apps": ["com.whatsapp"], "field": "TITLE",
               "mode": "ALL", "keywords": ["wake", "up"], "excludes": ["test"], "caseSensitive": true,
               "wholeWord": true, "skipOngoing": true, "cooldownSec": 60,
               "actions": [{"type": "alarm", "volume": 40}]}"""
        )
        val rule = Rule.fromJson(old)
        assertTrue(rule.contacts.isEmpty())
        assertEquals(
            Rule(
                id = "r1", name = "Old", apps = listOf("com.whatsapp"), field = MatchField.TITLE, mode = MatchMode.ALL,
                keywords = listOf("wake", "up"), excludes = listOf("test"), caseSensitive = true, wholeWord = true,
                skipOngoing = true, cooldownSec = 60, actions = listOf(RuleAction.Alarm(volume = 40)),
            ),
            rule,
        )
    }

    @Test
    fun `a 0_3_0 export imports unchanged`() {
        val export = JSONObject(
            """{"format": 1, "rules": [{"id": "a", "name": "A", "keywords": ["x"], "actions": []},
               {"id": "b", "name": "B", "actions": [{"type": "webhook", "url": "https://example.org"}]}],
               "settings": {"keepAlive": true}}"""
        )
        val config = Config.fromJson(export)
        assertEquals(listOf("A", "B"), config.rules.map { it.name })
        assertTrue(config.rules.all { it.contacts.isEmpty() })
        assertTrue(config.settings.keepAlive)
    }

    @Test
    fun `a contact entry that names nobody is dropped, the rest of the rule stays`() {
        val o = JSONObject(
            """{"id": "r", "name": "R", "contacts": [{"name": "  "}, {}, "junk", {"name": "Erika"},
               {"numbers": ["0171 1234567"]}], "actions": []}"""
        )
        val rule = Rule.fromJson(o)
        assertEquals("R", rule.name)
        assertEquals(listOf("Erika", "0171 1234567"), rule.contacts.map { it.label })
    }

    @Test
    fun `contacts written by a newer version with fields this one does not know still load`() {
        val o = JSONObject("""{"id": "r", "contacts": [{"name": "Erika", "photo": "x", "numbers": ["1"]}], "actions": []}""")
        assertEquals(listOf(RuleContact(name = "Erika", numbers = listOf("1"))), Rule.fromJson(o).contacts)
    }

    // -------------------------------------------------------- typed numbers (0.4.1) --

    @Test
    fun `typed numbers and prefixes survive a save and an export, in the shape 0_4_0 reads`() {
        val rule = Rule(name = "Berlin", contacts = listOf(
            max, RuleContact(name = "", numbers = listOf("+49 30*")), RuleContact(name = "", numbers = listOf("0171 1234567")),
        ))
        val json = Config(rules = listOf(rule)).toJson()
        assertEquals(rule, Config.fromJson(JSONObject(json.toString())).rules.single())
        // no new field: an entry with a number and no name, which 0.4.0 already keeps
        val prefix = json.getJSONArray("rules").getJSONObject(0).getJSONArray("contacts").getJSONObject(1)
        assertEquals("", prefix.getString("name"))
        assertEquals("+49 30*", prefix.getJSONArray("numbers").getString(0))
    }

    @Test
    fun `a 0_4_0 rule with picked contacts loads unchanged`() {
        val o = JSONObject(
            """{"id": "r", "name": "Max", "contacts": [{"name": "Max Mustermann", "altName": "Mustermann, Max",
               "numbers": ["+49 171 1234567"], "lookupKey": "0r12-A"}], "skipOngoing": false, "actions": []}"""
        )
        val rule = Rule.fromJson(o)
        assertEquals(listOf(RuleContact("Max Mustermann", "Mustermann, Max", listOf("+49 171 1234567"), "0r12-A")), rule.contacts)
        assertFalse(rule.contacts.single().isNumberOnly)
        assertFalse(rule.skipOngoing)
    }

    @Test
    fun `a rule without contacts writes an empty list, the format stays 1`() {
        val json = Config(rules = listOf(Rule())).toJson()
        assertEquals(1, json.getInt("format"))
        assertEquals(0, json.getJSONArray("rules").getJSONObject(0).getJSONArray("contacts").length())
    }
}
