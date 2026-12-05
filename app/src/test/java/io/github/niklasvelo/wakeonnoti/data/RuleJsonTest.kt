package io.github.niklasvelo.wakeonnoti.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rule options in config.json and exports: "Skip ongoing notifications", picked contacts. And the file's format. */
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

    // ------------------------------------------------------------------ the format --

    private val everything = Config(
        rules = listOf(
            Rule(
                id = "r", name = "All", enabled = false, apps = listOf("com.example.chat"),
                contacts = listOf(max, RuleContact(name = "", numbers = listOf("+49 30*"))),
                field = MatchField.TEXT, mode = MatchMode.REGEX, keywords = listOf("wake.*up"), excludes = listOf("test"),
                caseSensitive = true, wholeWord = true, skipOngoing = true, cooldownSec = 90,
                actions = listOf(
                    RuleAction.Alarm(soundUri = "content://media/1", useSystemVolume = true, volume = 40, vibrate = false, autoStopMin = 0),
                    RuleAction.Webhook(url = "https://example.org/hook", method = "PUT", headers = "Title: {title}", body = "{text}"),
                ),
            ),
        ),
        settings = Settings(keepAlive = true, logNotifications = false),
    )

    @Test
    fun `everything survives a round trip through the file`() {
        val file = JSONObject(everything.toJson().toString(2))

        assertFalse(Config.isNewer(file))
        assertEquals(everything, Config.fromJson(file))
        assertEquals(file.toString(), Config.fromJson(file).toJson().toString())
    }

    @Test
    fun `no format, format 1 and below are this version's`() {
        listOf("""{}""", """{"format": null}""", """{"format": 1}""", """{"format": 0}""", """{"format": "1"}""", """{"format": 1.0}""")
            .forEach { assertFalse(it, Config.isNewer(JSONObject(it))) }
    }

    @Test
    fun `a higher format, or one that does not read as a number, is newer`() {
        listOf(
            """{"format": 2}""", """{"format": 1.5}""", """{"format": 99999999999}""", """{"format": "2"}""",
            """{"format": "2.0-beta"}""", """{"format": ""}""", """{"format": true}""", """{"format": {"major": 2}}""",
            """{"format": [1]}""",
        ).forEach { assertTrue(it, Config.isNewer(JSONObject(it))) }
    }

    @Test
    fun `the import dialog warns only about what applies`() {
        val replaces = "This replaces your 2 rules and all settings with the 3 rules from the file."
        val newer = "\n\nThe file is from a newer WakeOnNoti: what this version does not know is left out, " +
            "so rules may behave differently. Update first to keep everything."
        val over = "\n\nYour current settings file is from a newer WakeOnNoti: importing writes over it. " +
            "A copy stays inside the app."

        assertEquals(replaces, importQuestion(2, 3, fileIsNewer = false, ownIsNewer = false))
        assertEquals(replaces + newer, importQuestion(2, 3, fileIsNewer = true, ownIsNewer = false))
        assertEquals(replaces + over, importQuestion(2, 3, fileIsNewer = false, ownIsNewer = true))
        assertEquals(replaces + newer + over, importQuestion(2, 3, fileIsNewer = true, ownIsNewer = true))
    }

    /**
     * A version leaves a newer file alone only if that file's format says it is newer. So whoever adds
     * a field, an action type or an enum value raises Config.FORMAT - and then these lists.
     */
    @Test
    fun `what format 1 holds - anything more needs a higher format`() {
        fun keys(o: JSONObject) = o.keys().asSequence().toSortedSet().joinToString(" ")
        val file = everything.toJson()
        val rule = file.getJSONArray("rules").getJSONObject(0)
        val actions = rule.getJSONArray("actions")

        assertEquals(1, Config.FORMAT)
        assertEquals("format rules settings", keys(file))
        assertEquals("keepAlive logNotifications", keys(file.getJSONObject("settings")))
        assertEquals(
            "actions apps caseSensitive contacts cooldownSec enabled excludes field id keywords mode name skipOngoing wholeWord",
            keys(rule),
        )
        assertEquals("altName lookupKey name numbers", keys(rule.getJSONArray("contacts").getJSONObject(0)))
        assertEquals("autoStopMin soundUri type useSystemVolume vibrate volume", keys(actions.getJSONObject(0)))
        assertEquals("body headers method type url", keys(actions.getJSONObject(1)))
        assertEquals("ANYWHERE TITLE TEXT", MatchField.entries.joinToString(" "))
        assertEquals("ANY ALL REGEX", MatchMode.entries.joinToString(" "))
    }
}
