package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.MatchMode
import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rule option "Skip ongoing notifications", picked contacts, and that neither changes anything else. */
class MatcherTest {
    private val catchAll = Rule()
    private val skipping = Rule(skipOngoing = true)

    private fun event(text: String = "Now playing", ongoing: Boolean, pkg: String = "com.example.player") =
        NotiEvent(pkg = pkg, appName = "Player", title = "Title", text = text, ongoing = ongoing)

    @Test
    fun `an ongoing notification does not fire a catch-all rule that skips them`() {
        assertFalse(Matcher.matches(skipping, event(ongoing = true)))
    }

    @Test
    fun `a normal notification still fires it`() {
        assertTrue(Matcher.matches(skipping, event(ongoing = false)))
    }

    @Test
    fun `without the option an ongoing notification fires as it always did`() {
        assertTrue(Matcher.matches(catchAll, event(ongoing = true)))
    }

    @Test
    fun `a foreground service counts as ongoing even without the flag`() {
        val player = event(ongoing = false).copy(foregroundService = true)
        assertFalse(Matcher.matches(skipping, player))
        assertTrue(Matcher.matches(catchAll, player))
    }

    @Test
    fun `the option is off unless a rule asks for it`() {
        assertFalse(Rule().skipOngoing)
    }

    @Test
    fun `a keyword that fits does not bring an ongoing notification back, in any mode`() {
        for (mode in MatchMode.entries) {
            val rule = skipping.copy(mode = mode, keywords = listOf("playing"))
            assertFalse("$mode", Matcher.matches(rule, event(ongoing = true)))
            assertTrue("$mode", Matcher.matches(rule, event(ongoing = false)))
        }
    }

    @Test
    fun `a chosen app does not bring an ongoing notification back`() {
        val rule = skipping.copy(apps = listOf("com.example.player"))
        assertFalse(Matcher.matches(rule, event(ongoing = true)))
        assertTrue(Matcher.matches(rule, event(ongoing = false)))
    }

    @Test
    fun `not being ongoing makes nothing match that did not match before`() {
        assertFalse(Matcher.matches(skipping.copy(keywords = listOf("alarm")), event(ongoing = false)))
        assertFalse(Matcher.matches(skipping.copy(excludes = listOf("playing")), event(ongoing = false)))
        assertFalse(Matcher.matches(skipping.copy(apps = listOf("com.other")), event(ongoing = false)))
    }

    // ------------------------------------------------------------- contacts (0.4.0) --

    private val erika = RuleContact(name = "Erika Musterfrau", numbers = listOf("+49 171 1234567"))

    private fun from(title: String, text: String = "Incoming call", pkg: String = "com.example.dialer") =
        NotiEvent(pkg = pkg, appName = "App", title = title, text = text)

    @Test
    fun `a rule with a contact fires only for that contact`() {
        val rule = Rule(contacts = listOf(erika))
        assertTrue(Matcher.matches(rule, from("Erika Musterfrau")))
        assertFalse(Matcher.matches(rule, from("Max Mustermann")))
    }

    @Test
    fun `one of several contacts is enough`() {
        val rule = Rule(contacts = listOf(RuleContact(name = "Max Mustermann"), erika))
        assertTrue(Matcher.matches(rule, from("Erika Musterfrau")))
        assertTrue(Matcher.matches(rule, from("Max Mustermann")))
        assertFalse(Matcher.matches(rule, from("Hans")))
    }

    @Test
    fun `contact, words and apps must all fit`() {
        val rule = Rule(contacts = listOf(erika), keywords = listOf("urgent"), apps = listOf("com.whatsapp"))
        assertTrue(Matcher.matches(rule, from("Erika Musterfrau", "urgent: call me", "com.whatsapp")))
        assertFalse(Matcher.matches(rule, from("Erika Musterfrau", "see you", "com.whatsapp")))
        assertFalse(Matcher.matches(rule, from("Max Mustermann", "urgent: call me", "com.whatsapp")))
        assertFalse(Matcher.matches(rule, from("Erika Musterfrau", "urgent: call me", "com.example.sms")))
    }

    @Test
    fun `a word that cancels still cancels a contact's notification`() {
        val rule = Rule(contacts = listOf(erika), excludes = listOf("missed"))
        assertFalse(Matcher.matches(rule, from("Erika Musterfrau", "missed call")))
    }

    @Test
    fun `skip ongoing still applies to a contact's call`() {
        val rule = Rule(contacts = listOf(erika), skipOngoing = true)
        assertFalse(Matcher.matches(rule, from("Erika Musterfrau").copy(ongoing = true)))
    }

    @Test
    fun `the matcher says which contact and how`() {
        val rule = Rule(contacts = listOf(RuleContact(name = "Max Mustermann"), erika))
        assertEquals(erika to ContactMatch.Via.NUMBER, Matcher.contact(rule, from("0171 1234567")))
        assertNull(Matcher.contact(rule, from("Hans")))
    }

    @Test
    fun `rules without contacts match exactly as before`() {
        for (e in listOf(from("Erika Musterfrau"), from("Hans", "wake up"), from("0171 1234567"))) {
            assertTrue(Matcher.matches(catchAll, e))
            assertEquals(
                Matcher.matches(Rule(keywords = listOf("wake")), e),
                e.text.contains("wake") || e.title.contains("wake"),
            )
        }
    }
}
