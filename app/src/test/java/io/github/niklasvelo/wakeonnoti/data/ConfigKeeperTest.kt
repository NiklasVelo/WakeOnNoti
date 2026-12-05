package io.github.niklasvelo.wakeonnoti.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * An unreadable config.json must not end in an app without rules and without a word, and what can
 * bring the rules back must survive what the user does next.
 */
class ConfigKeeperTest {
    /** A file in memory, which can be made to fail. */
    private class Disk : Slot {
        var bytes: ByteArray? = null
        var failWrites = false
        var failReads = false
        var writes = 0

        var text: String?
            get() = bytes?.toString(Charsets.UTF_8)
            set(value) {
                bytes = value?.toByteArray(Charsets.UTF_8)
            }

        override fun read(): ByteArray? {
            if (failReads) throw IOException("read failed")
            return bytes
        }

        override fun write(bytes: ByteArray): Boolean {
            if (failWrites) return false
            writes++
            this.bytes = bytes
            return true
        }

        override fun delete() {
            bytes = null
        }
    }

    private val current = Disk()
    private val lastGood = Disk()
    private val setAside = Disk()
    private val broken = Disk()
    private val vault = Disk()
    private val newerCopy = Disk()

    /** A new one is a new start of the app: the files stay, the memory does not. */
    private fun start() = ConfigKeeper(current, lastGood, setAside, broken, vault, newerCopy)

    private val doorbell = Rule(id = "a", name = "Doorbell", keywords = listOf("ring"))
    private val mum = Rule(id = "b", name = "Mum", contacts = listOf(RuleContact("Mum", numbers = listOf("0171 1"))))
    private val two = Config(listOf(doorbell, mum), Settings(keepAlive = true))
    /** What a switch toggled in the empty app saves. */
    private val onlyASwitch = Config(settings = Settings(logNotifications = false))

    private val damaged = """{"format": 1, "rules": [{"id": "a", "name": "Door"""

    private fun config(disk: Disk) = disk.text?.let { Config.fromJson(org.json.JSONObject(it)) }

    /** Two rules saved by an earlier run, then the file is damaged. */
    private fun damage(content: String = damaged) {
        assertTrue(start().save(two))
        current.text = content
    }

    // ------------------------------------------------------ the normal case --
    @Test
    fun `a fresh install has no rules, no problem and writes nothing`() {
        val keeper = start()
        val loaded = keeper.load()

        assertEquals(Config(), loaded.config)
        assertNull(loaded.problem)
        assertNull(keeper.restorable())
        listOf(current, lastGood, setAside, broken, vault).forEach { assertNull(it.bytes) }
    }

    @Test
    fun `a load that works keeps the last good state`() {
        current.text = two.toJson().toString()
        val loaded = start().load()

        assertEquals(two, loaded.config)
        assertNull(loaded.problem)
        assertEquals(two, config(lastGood))
        assertNull(setAside.bytes)
        assertNull(broken.bytes)
    }

    @Test
    fun `a load does not rewrite what has not changed`() {
        start().save(two)
        start().load()
        start().load()

        assertEquals(1, current.writes)
        assertEquals(1, lastGood.writes)
    }

    @Test
    fun `every save moves the last good state along`() {
        val keeper = start()
        keeper.save(two)
        keeper.save(Config(listOf(mum)))

        assertEquals(Config(listOf(mum)), config(current))
        assertEquals(Config(listOf(mum)), config(lastGood))
    }

    @Test
    fun `a save that fails leaves the last good state alone`() {
        val keeper = start()
        keeper.save(two)
        current.failWrites = true

        assertFalse(keeper.save(Config()))
        assertEquals(two, config(lastGood))
    }

    @Test
    fun `a last good state that cannot be written does not stop the save`() {
        lastGood.failWrites = true

        assertTrue(start().save(two))
        assertEquals(two, config(current))
    }

    // -------------------------------------------------------------- damaged --
    @Test
    fun `a damaged file is reported, kept for analysis and not touched`() {
        damage()
        val loaded = start().load()

        assertEquals(Config(), loaded.config)
        assertNotNull(loaded.problem)
        assertEquals(damaged, current.text)
        assertEquals(damaged, broken.text)
    }

    @Test
    fun `the copy for analysis is byte for byte the file`() {
        val bytes = byteArrayOf('{'.code.toByte(), 0, 0xC3.toByte(), 0xFF.toByte(), 0)
        current.bytes = bytes
        start().load()

        assertArrayEquals(bytes, broken.bytes)
    }

    @Test
    fun `the state from before can be restored`() {
        damage()
        val keeper = start().apply { load() }

        assertEquals(two, keeper.restorable())
        assertEquals(two, keeper.restore())
        assertEquals(two, config(current))
        assertEquals(two, config(lastGood))
        assertNull(setAside.bytes)
        assertNull(keeper.restorable())
        // the unreadable file stays for analysis
        assertEquals(damaged, broken.text)

        val next = start()
        val loaded = next.load()
        assertEquals(two, loaded.config)
        assertNull(loaded.problem)
        assertNull(next.restorable())
    }

    @Test
    fun `empty, cut off, zeroed and foreign files all count as damaged`() {
        listOf("", "   ", "{", "\u0000\u0000\u0000\u0000", "[]", "{}", """{"rules": 3}""", "hello").forEach { content ->
            setAside.bytes = null
            damage(content)
            val keeper = start()

            assertNotNull(content, keeper.load().problem)
            assertEquals(content, two, keeper.restorable())
        }
    }

    @Test
    fun `starting again with the file still damaged changes nothing`() {
        damage()
        start().load()
        val keeper = start()
        val loaded = keeper.load()

        assertNotNull(loaded.problem)
        assertEquals(two, keeper.restorable())
        assertEquals(two, config(lastGood))
        assertEquals(damaged, current.text)
    }

    /** The trap: the save after a loss makes the empty app the last good state. */
    @Test
    fun `a save after the loss does not take the state from before`() {
        damage()
        val keeper = start().apply { load() }
        keeper.save(onlyASwitch)

        assertEquals(onlyASwitch, config(lastGood))
        assertEquals(two, keeper.restorable())

        val next = start()
        val loaded = next.load()
        assertEquals(onlyASwitch, loaded.config)
        assertNull(loaded.problem)
        assertEquals(two, next.restorable())
        assertEquals(two, next.restore())
        assertEquals(two, config(current))
    }

    @Test
    fun `a restore that cannot be written keeps the offer`() {
        damage()
        val keeper = start().apply { load() }
        current.failWrites = true

        assertNull(keeper.restore())
        assertEquals(damaged, current.text)
        assertEquals(two, keeper.restorable())

        current.failWrites = false
        assertEquals(two, keeper.restore())
    }

    @Test
    fun `there is nothing to restore without a loss`() {
        val keeper = start()
        keeper.save(two)

        assertNull(keeper.restore())
        assertEquals(two, config(current))
    }

    @Test
    fun `discarding ends it, the next start included`() {
        damage()
        val keeper = start().apply { load() }

        // nothing saved yet: discarding alone has to replace the damaged file
        assertTrue(keeper.discard(Config()))
        assertNull(keeper.restorable())

        val next = start()
        assertNull(next.load().problem)
        assertNull(next.restorable())
    }

    @Test
    fun `discarding keeps what was added since`() {
        damage()
        val keeper = start().apply { load() }
        val added = Config(listOf(Rule(id = "c", name = "New")))
        keeper.save(added)
        keeper.discard(added)

        assertEquals(added, config(current))
        assertNull(start().apply { load() }.restorable())
    }

    @Test
    fun `a second loss before the first was dealt with keeps both`() {
        damage()
        val added = Rule(id = "c", name = "New")
        start().apply { load() }.save(Config(listOf(added)))
        current.text = damaged

        val keeper = start().apply { load() }

        assertEquals(listOf(doorbell, mum, added), keeper.restorable()?.rules)
    }

    @Test
    fun `a second loss takes the newer form of a rule that is in both`() {
        damage()
        val edited = doorbell.copy(name = "Front door")
        start().apply { load() }.save(Config(listOf(edited)))
        current.text = damaged

        val keeper = start().apply { load() }

        assertEquals(listOf(mum, edited), keeper.restorable()?.rules)
    }

    @Test
    fun `a second loss after only a switch keeps the first one's rules`() {
        damage()
        start().apply { load() }.save(onlyASwitch)
        current.text = damaged

        assertEquals(two, start().apply { load() }.restorable())
    }

    @Test
    fun `damaged with no earlier state is still reported`() {
        current.text = damaged
        val keeper = start()

        assertNotNull(keeper.load().problem)
        assertNull(keeper.restorable())
        assertEquals(damaged, broken.text)
    }

    @Test
    fun `a last good state without rules is nothing to offer`() {
        start().save(onlyASwitch)
        current.text = damaged
        val keeper = start()

        assertNotNull(keeper.load().problem)
        assertNull(keeper.restorable())
    }

    @Test
    fun `a damaged last good state is nothing to offer`() {
        current.text = damaged
        lastGood.text = "{"
        val keeper = start()

        assertNotNull(keeper.load().problem)
        assertNull(keeper.restorable())
    }

    // --------------------------------------------------- unopened and gone --
    @Test
    fun `a file that cannot be opened is a loss too`() {
        start().save(two)
        current.failReads = true
        val keeper = start()
        val loaded = keeper.load()

        assertNotNull(loaded.problem)
        assertEquals(two, keeper.restorable())
        assertNull(broken.bytes)
    }

    @Test
    fun `a file that is gone although it had rules is a loss`() {
        start().save(two)
        current.delete()
        val keeper = start()

        assertNotNull(keeper.load().problem)
        assertEquals(two, keeper.restorable())
    }

    @Test
    fun `a file that is gone and held no rules is not`() {
        start().save(onlyASwitch)
        current.delete()

        assertNull(start().load().problem)
    }

    // ---------------------------------------------------------- full storage --
    @Test
    fun `while the state cannot be set aside, no save takes the only copy of it`() {
        damage()
        setAside.failWrites = true
        val keeper = start().apply { load() }

        assertEquals(two, keeper.restorable())
        assertTrue(keeper.save(onlyASwitch))
        assertEquals(two, config(lastGood))

        setAside.failWrites = false
        assertTrue(keeper.save(onlyASwitch))
        assertEquals(two, config(setAside))
        assertEquals(onlyASwitch, config(lastGood))
    }

    @Test
    fun `restore works from memory when the state could not be set aside`() {
        damage()
        setAside.failWrites = true
        val keeper = start().apply { load() }

        assertEquals(two, keeper.restore())
        assertEquals(two, config(current))
        assertNull(keeper.restorable())
    }

    // --------------------------------------------------- files of 0.2.9 --
    private val token = "autoai-device-token-4711"
    private val old = """{"rules": [{"id": "a", "name": "Tell it", "actions": [{"type": "autoai"}]}],
        "settings": {"keepAlive": true, "autoAiToken": "$token"}}"""

    @Test
    fun `an old file is cleaned as it is read, and no copy holds its token`() {
        current.text = old
        val loaded = start().load()

        assertEquals("Rule \"Tell it\" had an AutoAI action; it was removed – use a webhook", loaded.notice)
        assertFalse(current.text!!.contains(token))
        assertFalse(lastGood.text!!.contains(token))
        assertNull(start().load().notice)
    }

    @Test
    fun `an old file that cannot be written is cleaned at the next start, its copy already now`() {
        current.text = old
        current.failWrites = true
        val loaded = start().load()

        assertNull(loaded.notice)
        assertNull(loaded.problem)
        assertFalse(lastGood.text!!.contains(token))
    }

    @Test
    fun `a damaged old file keeps neither its token in the copy nor anything of itself in the reason`() {
        current.text = """{"settings": {"autoAiToken": "$token"}, "rules": [{"actions": [{"type": "webhook",
            "headers": "X-Secret: webhook-secret"}"""
        val problem = start().load().problem!!

        assertFalse(broken.text!!.contains(token))
        assertTrue(broken.text!!.contains("webhook-secret"))
        assertFalse(problem.reason, problem.reason.contains("secret"))
        assertFalse(problem.reason, problem.reason.contains(token))
    }

    // ------------------------------- webhook passwords and tokens (the vault) --
    // made-up tokens, put together from parts: GitHub's push protection rejects them in one piece
    private val botToken = "123456789:" + "AAHk3vLq9xZ0" + "aBcDeFgHiJkLmNoPqRsTuVw"
    private val bearer = listOf("ey" + "JhbGciOiJIUzI1NiJ9", "e30", "ZRrHA1JJJW8opsbCGfG_" + "HACGpVUMN_a9IV7pAx_Zmeo").joinToString(".")
    private val telegram = Rule(
        id = "t", name = "Telegram",
        actions = listOf(RuleAction.Webhook(url = "https://api.telegram.org/bot$botToken/sendMessage?chat_id=42&text={text}", method = "GET")),
    )
    private val home = Rule(
        id = "h", name = "Home",
        actions = listOf(RuleAction.Alarm(), RuleAction.Webhook(url = "https://home.example/api/notify", headers = "Authorization: Bearer $bearer\nTitle: {title}")),
    )
    private val withTokens = Config(listOf(telegram, home, doorbell))

    private fun Disk.holds(secret: String) = text?.contains(secret) == true

    @Test
    fun `config_json holds no password or token, the vault does, and a start puts them together`() {
        assertTrue(start().save(withTokens))

        assertFalse(current.holds(botToken))
        assertFalse(current.holds(bearer))
        assertTrue(current.holds("Authorization: Bearer {secret:"))
        assertTrue(current.holds("Title: {title}"))
        assertTrue(vault.holds(botToken))
        assertTrue(vault.holds(bearer))

        val loaded = start().load()
        assertEquals(withTokens, loaded.config)
        assertTrue(loaded.missing.isEmpty())
    }

    @Test
    fun `the backup alone - config_json on a new phone - names the rules to fill in, and is not rewritten`() {
        start().save(withTokens)
        val backedUp = current.text
        // a new phone: Android's backup brings config.json back, and nothing else
        listOf(lastGood, setAside, broken, vault).forEach { it.bytes = null }
        current.writes = 0

        val loaded = start().load()

        assertNull(loaded.problem)
        assertEquals(listOf("Telegram", "Home"), loaded.missing.map { it.name })
        assertEquals(3, loaded.config.rules.size)
        assertTrue(Credentials.missing(loaded.config.rules[0]))
        assertFalse(Credentials.missing(loaded.config.rules[2]))
        assertEquals(0, current.writes)
        assertEquals(backedUp, current.text)
    }

    @Test
    fun `a password entered again on the new phone goes to the vault`() {
        start().save(withTokens)
        vault.bytes = null
        lastGood.bytes = null
        val keeper = start()
        val restored = keeper.load().config
        val fixed = restored.copy(rules = restored.rules.map { r -> if (r.id == "h") home else r })

        assertTrue(keeper.save(fixed))
        val again = start().load()
        assertEquals(listOf("Telegram"), again.missing.map { it.name })
        assertEquals(home, again.config.rules.single { it.id == "h" })
    }

    @Test
    fun `a file from before the vault is split as it is read, and an old backup restored too`() {
        current.text = withTokens.toJson().toString()
        val loaded = start().load()

        assertEquals(withTokens, loaded.config)
        assertTrue(loaded.missing.isEmpty())
        assertFalse(current.holds(botToken))
        assertFalse(current.holds(bearer))
        assertTrue(vault.holds(botToken))
        // the copies on this phone keep the values themselves
        assertTrue(lastGood.holds(botToken))
        assertEquals(withTokens, start().load().config)
    }

    @Test
    fun `a file from before the vault that cannot be split now is split at the next start`() {
        current.text = withTokens.toJson().toString()
        vault.failWrites = true
        assertEquals(withTokens, start().load().config)
        assertTrue(current.holds(botToken))

        vault.failWrites = false
        start().load()
        assertFalse(current.holds(botToken))
        assertEquals(withTokens, start().load().config)
    }

    @Test
    fun `a vault that cannot be written fails the save and leaves config_json as it was`() {
        val keeper = start()
        keeper.save(Config(listOf(doorbell)))
        val before = current.text
        vault.failWrites = true

        assertFalse(keeper.save(withTokens))
        assertEquals(before, current.text)
        assertEquals(Config(listOf(doorbell)), config(lastGood))
    }

    @Test
    fun `a save of the same tokens writes the vault once and keeps the markers`() {
        val keeper = start()
        keeper.save(withTokens)
        val file = current.text
        keeper.save(withTokens.copy(settings = Settings(keepAlive = true)))
        start().load()

        assertEquals(1, vault.writes)
        fun rules(text: String?) = org.json.JSONObject(text!!).getJSONArray("rules").toString()
        assertEquals(rules(file), rules(current.text))
    }

    @Test
    fun `a changed token stays in the vault until the file naming it is replaced, not longer`() {
        val keeper = start()
        keeper.save(Config(listOf(telegram)))
        val newToken = "987654321:" + "BBGq8wPz7yX1" + "cDeFgHiJkLmNoPqRsTuVwXy"
        val changed = telegram.copy(actions = listOf(RuleAction.Webhook(url = "https://api.telegram.org/bot$newToken/sendMessage")))

        // as if the phone died right after the vault was written: the old config.json still finds its token
        current.failWrites = true
        assertFalse(keeper.save(Config(listOf(changed))))
        assertTrue(vault.holds(botToken))
        assertTrue(vault.holds(newToken))
        assertEquals(Config(listOf(telegram)), start().load().config)

        current.failWrites = false
        start().apply { load() }.save(Config(listOf(changed)))
        assertFalse(vault.holds(botToken))
        assertEquals(Config(listOf(changed)), start().load().config)
    }

    @Test
    fun `a deleted rule takes its token out of the vault`() {
        val keeper = start()
        keeper.save(withTokens)
        keeper.save(Config(listOf(home, doorbell)))

        assertFalse(vault.holds(botToken))
        assertTrue(vault.holds(bearer))
    }

    @Test
    fun `an export names the tokens, this phone fills them back in, another one cannot`() {
        val keeper = start().apply { load() }
        keeper.save(withTokens)
        val export = keeper.export(withTokens).toJson().toString()

        assertFalse(export.contains(botToken))
        assertFalse(export.contains(bearer))
        // an export holds the rest of the webhook as it was
        assertTrue(export.contains("chat_id=42"))

        val imported = Config.fromJson(org.json.JSONObject(export))
        assertEquals(withTokens, keeper.reveal(imported))

        val elsewhere = ConfigKeeper(Disk(), Disk(), Disk(), Disk(), Disk(), Disk()).apply { load() }
        val there = elsewhere.reveal(imported)
        assertEquals(listOf("Telegram", "Home"), there.rules.filter { Credentials.missing(it) }.map { it.name })
    }

    @Test
    fun `an export of a token not saved yet names it with a marker that fills in nowhere`() {
        val keeper = start().apply { load() }
        val export = keeper.export(Config(listOf(telegram)))

        assertFalse(export.toJson().toString().contains(botToken))
        assertTrue(Credentials.missing(keeper.reveal(export).rules.single()))
        assertNull(vault.bytes)
    }

    @Test
    fun `a restore after a loss brings the tokens back`() {
        start().save(withTokens)
        current.text = damaged
        val keeper = start().apply { load() }
        keeper.save(onlyASwitch)

        assertEquals(withTokens, keeper.restore())
        assertFalse(current.holds(botToken))
        assertEquals(withTokens, start().load().config)
    }

    @Test
    fun `a vault that does not read leaves the markers, as on a new phone`() {
        start().save(withTokens)
        vault.text = "{ not json"

        val loaded = start().load()
        assertNull(loaded.problem)
        assertEquals(listOf("Telegram", "Home"), loaded.missing.map { it.name })
    }

    // ------------------------------------------------- the file's format --
    /** What a later version might write: format 2, with things this one has never heard of. */
    private val newerFile = """{"format": 2, "profiles": [{"name": "Night"}],
        "rules": [{"id": "n", "name": "Night", "keywords": ["wake"], "quietHours": "22-6", "mode": "NONE_OF",
            "actions": [{"type": "alarm", "volume": 40, "fadeInSec": 30},
                {"type": "webhook", "url": "https://home.example/hook", "headers": "Authorization: Bearer {secret:known1}"},
                {"type": "sms", "pin": "{secret:newer2}"}]}],
        "settings": {"keepAlive": true, "theme": "dark"}}"""
    private val newerVault = """{"format": 1, "secrets": {"known1": "made-up-value-one", "newer2": "made-up-value-two"}}"""

    /** A phone where a newer version ran: its file, its vault, its last good state. */
    private fun newer(content: String = newerFile) {
        current.text = content
        vault.text = newerVault
        lastGood.text = content
    }

    private fun assertUntouched(content: String = newerFile) {
        assertEquals(content, current.text)
        assertEquals(newerVault, vault.text)
        assertEquals(content, lastGood.text)
        listOf(current, vault, lastGood, broken).forEach { assertEquals(0, it.writes) }
    }

    @Test
    fun `a file without a format is format 1, read and saved as ever`() {
        current.text = """{"rules": [{"id": "a", "name": "Doorbell", "keywords": ["ring"]}]}"""
        val keeper = start()
        val loaded = keeper.load()

        assertFalse(loaded.fromNewer)
        assertFalse(keeper.fromNewer)
        assertEquals("Doorbell", loaded.config.rules.single().name)
        assertTrue(keeper.save(two))
        assertEquals(1, org.json.JSONObject(current.text!!).getInt("format"))
        assertNull(newerCopy.bytes)
    }

    @Test
    fun `a file of format 1 is read and saved as ever`() {
        current.text = two.toJson().put("format", 1).toString()
        val keeper = start()
        val loaded = keeper.load()

        assertFalse(loaded.fromNewer)
        assertEquals(two, loaded.config)
        assertTrue(keeper.save(onlyASwitch))
        assertEquals(onlyASwitch, config(current))
    }

    @Test
    fun `a newer file is read as far as it goes`() {
        newer()
        val keeper = start()
        val loaded = keeper.load()

        assertTrue(loaded.fromNewer)
        assertTrue(keeper.fromNewer)
        assertNull(loaded.problem)
        assertNull(loaded.notice)
        val rule = loaded.config.rules.single()
        assertEquals("Night", rule.name)
        assertEquals(listOf("wake"), rule.keywords)
        assertEquals(
            listOf(RuleAction.Alarm(volume = 40), RuleAction.Webhook(url = "https://home.example/hook", headers = "Authorization: Bearer made-up-value-one")),
            rule.actions,
        )
        assertTrue(loaded.config.settings.keepAlive)
        assertTrue(loaded.missing.isEmpty())
    }

    @Test
    fun `nothing cuts a newer file down - not the start, not a save, not a later start`() {
        newer()
        repeat(2) {
            val keeper = start()
            val read = keeper.load().config
            assertUntouched()

            assertFalse(keeper.save(read))
            assertFalse(keeper.save(read.copy(settings = Settings(logNotifications = false))))
            assertFalse(keeper.save(Config()))
            assertUntouched()
        }
        assertNull(newerCopy.bytes)
        assertNull(setAside.bytes)
    }

    @Test
    fun `a newer file is not cleaned up or split either`() {
        // both would be done to a file of this version's format: an old setting, a token written out
        val content = """{"format": 7, "rules": [{"id": "t", "actions": [{"type": "webhook",
            "url": "https://api.telegram.org/bot$botToken/sendMessage"}]}], "settings": {"autoAiToken": "$token"}}"""
        newer(content)

        assertTrue(start().load().fromNewer)
        assertUntouched(content)
    }

    @Test
    fun `a newer file this version cannot read at all is reported and stays`() {
        val content = """{"format": 2, "ruleSets": []}"""
        newer(content)
        val keeper = start()
        val loaded = keeper.load()

        assertTrue(loaded.fromNewer)
        assertNotNull(loaded.problem)
        assertEquals(Config(), loaded.config)
        assertFalse(keeper.save(onlyASwitch))
        assertFalse(keeper.discard(onlyASwitch))
        assertUntouched(content)
    }

    @Test
    fun `replacing a newer file on the user's say-so keeps a copy of it first`() {
        newer()
        val keeper = start()
        val read = keeper.load().config

        assertTrue(keeper.replace(read))
        assertEquals(newerFile, newerCopy.text)
        assertFalse(keeper.fromNewer)
        assertEquals(1, org.json.JSONObject(current.text!!).getInt("format"))
        // and from then on it is this version's file
        assertTrue(keeper.save(two))
        val next = start().load()
        assertFalse(next.fromNewer)
        assertEquals(two, next.config)
        assertEquals(newerFile, newerCopy.text)
    }

    @Test
    fun `without the copy a newer file is not replaced`() {
        newer()
        newerCopy.failWrites = true
        val keeper = start().apply { load() }

        assertFalse(keeper.replace(two))
        assertTrue(keeper.fromNewer)
        assertFalse(keeper.save(two))
        assertUntouched()
    }

    @Test
    fun `a replace that cannot write config_json leaves the file, and the lock`() {
        newer()
        val keeper = start().apply { load() }
        current.failWrites = true

        assertFalse(keeper.replace(two))
        assertTrue(keeper.fromNewer)
        assertEquals(newerFile, current.text)
        // the tokens only the newer parts name are still there
        assertTrue(vault.holds("made-up-value-two"))

        current.failWrites = false
        assertFalse(keeper.save(two))
        assertEquals(newerFile, current.text)
        assertTrue(keeper.replace(two))
        assertEquals(two, config(current))
    }

    @Test
    fun `replace is an ordinary save where there is no newer file`() {
        assertTrue(start().replace(two))
        assertEquals(two, config(current))
        assertNull(newerCopy.bytes)
    }

    @Test
    fun `a restore over a newer file keeps its copy, a discard leaves it`() {
        damage()
        start().load()  // sets the two rules aside
        current.text = newerFile

        val discarding = start().apply { load() }
        val aside = setAside.bytes
        assertFalse(discarding.discard(Config()))
        assertEquals(newerFile, current.text)

        setAside.bytes = aside
        val restoring = start().apply { load() }
        assertEquals(two, restoring.restore())
        assertEquals(two, config(current))
        assertEquals(newerFile, newerCopy.text)
    }

    @Test
    fun `an export of a newer file is that file, with everything in it`() {
        newer()
        val keeper = start()
        val read = keeper.load().config

        assertEquals(newerFile, keeper.exportText(read))
        assertEquals(newerFile, keeper.exportText(Config()))
    }

    @Test
    fun `a newer file with a token written out is not given out`() {
        newer("""{"format": 2, "rules": [{"id": "t", "actions": [{"type": "webhook",
            "url": "https://api.telegram.org/bot$botToken/sendMessage"}]}]}""")
        val keeper = start()

        assertNull(keeper.exportText(keeper.load().config))
    }

    @Test
    fun `an export of this version's file is in its format, without the tokens`() {
        val keeper = start().apply { load() }
        keeper.save(withTokens)
        val export = keeper.exportText(withTokens)!!

        assertFalse(export.contains(botToken))
        assertFalse(export.contains(bearer))
        assertFalse(Config.isNewer(org.json.JSONObject(export)))
        assertEquals(withTokens, keeper.reveal(Config.fromJson(org.json.JSONObject(export))))
    }
}
