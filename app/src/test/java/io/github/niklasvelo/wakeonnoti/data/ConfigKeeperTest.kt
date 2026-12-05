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

    /** A new one is a new start of the app: the files stay, the memory does not. */
    private fun start() = ConfigKeeper(current, lastGood, setAside, broken)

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
        listOf(current, lastGood, setAside, broken).forEach { assertNull(it.bytes) }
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
}
