package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleContact
import io.github.niklasvelo.wakeonnoti.data.numberLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Numbers typed into a rule (0.4.1): a whole number, or a prefix such as an area code. */
class NumberPrefixTest {
    private fun typed(number: String) = RuleContact(name = "", numbers = listOf(number))

    private fun call(title: String, text: String = "Incoming call", people: List<NotiPerson> = emptyList()) =
        NotiEvent(pkg = "com.samsung.android.incallui", appName = "Call", title = title, text = text,
            people = people, category = NotiEvent.CATEGORY_CALL)

    // ------------------------------------------------------------- prefixes --

    @Test
    fun `an area code fits however either side is written`() {
        for (prefix in listOf("030", "+49 30", "0049 30", "+49 (0) 30", "+49-30", "(030)")) {
            for (number in listOf("030 1234567", "+49 30 1234567", "0049301234567", "+49 (0)30 123 45 67", "030/123-4567")) {
                assertTrue("$prefix / $number", ContactMatch.startsWith(number, prefix))
            }
        }
    }

    @Test
    fun `another area code or network does not fit`() {
        assertFalse(ContactMatch.startsWith("040 1234567", "030"))
        assertFalse(ContactMatch.startsWith("+49 40 1234567", "+49 30"))
        assertFalse(ContactMatch.startsWith("0171 1234567", "0172"))
        // "030" is not "03": a prefix is compared digit by digit from the front
        assertTrue(ContactMatch.startsWith("030 1234567", "03"))
        assertFalse(ContactMatch.startsWith("0301234567", "0302"))
    }

    @Test
    fun `a country code fits that country and numbers written without one`() {
        assertTrue(ContactMatch.startsWith("+49 171 1234567", "+49"))
        assertTrue(ContactMatch.startsWith("0171 1234567", "+49"))  // a call from within the country
        assertFalse(ContactMatch.startsWith("+43 664 1234567", "+49"))
        assertFalse(ContactMatch.startsWith("+43 664 1234567", "0049"))
        assertTrue(ContactMatch.startsWith("+43 664 1234567", "+43 664"))
        assertFalse(ContactMatch.startsWith("+49 30 1234567", "+43 30"))
    }

    @Test
    fun `country codes of one, two and three digits split right`() {
        assertTrue(ContactMatch.startsWith("+1 650 555 0101", "+1 650"))
        assertTrue(ContactMatch.startsWith("+1 650 555 0101", "650"))
        assertTrue(ContactMatch.startsWith("+352 621 123 456", "+352 621"))
        assertFalse(ContactMatch.startsWith("+352 621 123 456", "+35"))  // not a country code of its own
        assertTrue(ContactMatch.startsWith("+7 495 1234567", "+7 495"))
    }

    @Test
    fun `a prefix with nothing in it fits nothing`() {
        for (empty in listOf("", "0", "00", "+", "*", " - ")) {
            assertFalse(empty, ContactMatch.validPrefix(empty))
            assertFalse(empty, ContactMatch.startsWith("030 1234567", empty))
        }
        assertTrue(ContactMatch.validPrefix("+49"))
        assertTrue(ContactMatch.validPrefix("030"))
    }

    // --------------------------------------------------- in a rule's contacts --

    @Test
    fun `an unknown caller's number in the title fits a typed prefix`() {
        val c = typed("+49 30*")
        assertEquals(ContactMatch.Via.PREFIX, ContactMatch.match(c, call("030 1234567")))
        assertEquals(ContactMatch.Via.PREFIX, ContactMatch.match(c, call("+49 30 1234567")))
        assertNull(ContactMatch.match(c, call("+49 40 1234567")))
    }

    @Test
    fun `a tel person fits a typed prefix`() {
        val e = call("Unknown", people = listOf(NotiPerson(uri = "tel:%2B49301234567")))
        assertEquals(ContactMatch.Via.PREFIX, ContactMatch.match(typed("030*"), e))
    }

    @Test
    fun `a typed whole number fits that number only`() {
        val c = typed("0171 1234567")
        assertEquals(ContactMatch.Via.NUMBER, ContactMatch.match(c, call("+49 171 1234567")))
        assertNull(ContactMatch.match(c, call("+49 171 1234568")))
        assertNull(ContactMatch.match(c, call("+49 171 12345678")))
    }

    @Test
    fun `a saved contact that shows only its name is not found by a prefix`() {
        // the limit the editor names: no number in the notification, nothing to compare
        assertNull(ContactMatch.match(typed("+49*"), call("Erika Musterfrau")))
    }

    @Test
    fun `a call with the number only in its text fits, a chat does not`() {
        val c = typed("030*")
        assertEquals(ContactMatch.Via.PREFIX, ContactMatch.match(c, call("Incoming call", "030 1234567")))
        val chat = NotiEvent(pkg = "com.whatsapp", appName = "WhatsApp", title = "Bob", text = "call me at 030 1234567")
        assertNull(ContactMatch.match(c, chat))
    }

    @Test
    fun `a missed call with the number in its text fits`() {
        val missed = NotiEvent(pkg = "com.samsung.android.dialer", appName = "Phone", title = "Missed call",
            text = "+49 30 1234567", category = NotiEvent.CATEGORY_MISSED_CALL)
        assertEquals(ContactMatch.Via.PREFIX, ContactMatch.match(typed("030*"), missed))
    }

    @Test
    fun `an SMS from an unknown number fits a prefix by its title`() {
        val sms = NotiEvent(pkg = "com.samsung.android.messaging", appName = "Messages", title = "+49 30 1234567", text = "hi")
        assertTrue(Matcher.matches(Rule(contacts = listOf(typed("030*"))), sms))
    }

    // --------------------------------------------------------------- adding --

    @Test
    fun `adding a number keeps it as typed and marks a prefix`() {
        val list = ContactMatch.addNumber(emptyList(), " +49 30 ", prefix = true)
        assertEquals(listOf(RuleContact(name = "", numbers = listOf("+49 30*"))), list)
        assertEquals("+49 30…", list.single().label)
        assertTrue(list.single().isNumberOnly)
        assertEquals(listOf("0171 1234567"), ContactMatch.addNumber(emptyList(), "0171 1234567", prefix = false).single().numbers)
    }

    @Test
    fun `the same number or prefix twice is added once, a number and its prefix are two`() {
        var list = ContactMatch.addNumber(emptyList(), "030", prefix = true)
        list = ContactMatch.addNumber(list, "+49 30", prefix = true)
        list = ContactMatch.addNumber(list, "0171 1234567", prefix = false)
        list = ContactMatch.addNumber(list, "+49 171 1234567", prefix = false)
        list = ContactMatch.addNumber(list, "0171 1234567", prefix = true)
        assertEquals(listOf("030*", "0171 1234567", "0171 1234567*"), list.map { it.numbers.single() })
    }

    @Test
    fun `a typed number next to a picked contact stays its own entry`() {
        val erika = RuleContact(name = "Erika", numbers = listOf("0171 1234567"), lookupKey = "0r1-E")
        val list = ContactMatch.add(ContactMatch.addNumber(emptyList(), "030", prefix = true), erika)
        assertEquals(2, list.size)
        assertFalse(list[1].isNumberOnly)
    }

    @Test
    fun `labels read as typed`() {
        assertEquals("030…", numberLabel("030*"))
        assertEquals("030 1234", numberLabel("030 1234"))
    }
}
