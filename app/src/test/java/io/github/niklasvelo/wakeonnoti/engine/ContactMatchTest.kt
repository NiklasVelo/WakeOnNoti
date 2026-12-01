package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.RuleContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a notification is from a picked contact: by contact link, number or name. */
class ContactMatchTest {
    private val max = RuleContact(
        name = "Max Mustermann", altName = "Mustermann, Max",
        numbers = listOf("+49 171 1234567"), lookupKey = "3789i1a2b3c4d.0r12-ABCDEF",
    )

    private fun event(title: String, text: String = "Incoming call", people: List<NotiPerson> = emptyList(), callType: Int = 0) =
        NotiEvent(pkg = "com.example.dialer", appName = "Phone", title = title, text = text, people = people, callType = callType)

    // ------------------------------------------------------------------ names --

    @Test
    fun `the name in the title fits, in any case`() {
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(max, event("Max Mustermann")))
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(max, event("MAX MUSTERMANN")))
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(max, event("Family · Max Mustermann", "hi")))
    }

    @Test
    fun `the name the other way round fits too`() {
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(max, event("Mustermann, Max")))
    }

    @Test
    fun `only whole names count`() {
        val anna = RuleContact(name = "Anna")
        assertNull(ContactMatch.match(anna, event("Annalena")))
        assertNull(ContactMatch.match(anna, event("Hanna")))
        assertNotNull(ContactMatch.match(anna, event("Anna")))
        assertNotNull(ContactMatch.match(anna, event("Anna (2 messages)")))
    }

    @Test
    fun `part of a longer name is not enough`() {
        assertNull(ContactMatch.match(max, event("Max")))
        assertNull(ContactMatch.match(max, event("Max Muster")))
    }

    @Test
    fun `the name in the text does not count`() {
        // "Anna: are you coming?" in someone else's chat is not Anna writing
        assertNull(ContactMatch.match(RuleContact(name = "Anna"), event("Bob", "Anna said she is coming")))
    }

    @Test
    fun `bidi marks and odd spacing around a name do not matter`() {
        assertNotNull(ContactMatch.match(max, event("\u2068Max  Mustermann\u2069")))
        assertNotNull(ContactMatch.match(max, event("Max\u00A0Mustermann")))
    }

    @Test
    fun `umlauts ignore case too`() {
        assertNotNull(ContactMatch.match(RuleContact(name = "Jörg Äpfel"), event("JÖRG ÄPFEL")))
    }

    @Test
    fun `a person of that name fits even when the title says something else`() {
        val e = event("Incoming call", people = listOf(NotiPerson(name = "Max Mustermann")))
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(max, e))
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(max, event("Incoming call", people = listOf(NotiPerson(uri = "name:Max%20Mustermann")))))
    }

    @Test
    fun `somebody else does not fit`() {
        assertNull(ContactMatch.match(max, event("Erika Musterfrau")))
        assertNull(ContactMatch.match(max, event("+49 151 7654321")))
    }

    // ---------------------------------------------------------------- numbers --

    @Test
    fun `numbers match however they are written`() {
        for (other in listOf("+491711234567", "0171 1234567", "0171/1234567", "0049 171 1234567", "(0171) 123-4567",
            "+49 (0) 171 1234567", "171 1234567")) {
            assertTrue(other, ContactMatch.sameNumber("+49 171 1234567", other))
        }
    }

    @Test
    fun `different numbers do not match`() {
        assertFalse(ContactMatch.sameNumber("+49 171 1234567", "+49 151 1234567"))  // same subscriber digits, other network
        assertFalse(ContactMatch.sameNumber("0171 1234567", "0151 1234567"))
        assertFalse(ContactMatch.sameNumber("+49 171 1234567", "+43 171 1234567"))  // other country
        assertFalse(ContactMatch.sameNumber("+49 171 1234567", "+49 171 1234568"))
        assertFalse(ContactMatch.sameNumber("1234567", ""))
    }

    @Test
    fun `short landline numbers still match their international form`() {
        assertTrue(ContactMatch.sameNumber("030 123456", "+49 30 123456"))
    }

    @Test
    fun `short numbers must be the same digits`() {
        assertTrue(ContactMatch.sameNumber("112", "112"))
        assertFalse(ContactMatch.sameNumber("22112", "112"))
    }

    @Test
    fun `the number in the title fits`() {
        assertEquals(ContactMatch.Via.NUMBER, ContactMatch.match(max, event("0171 1234567")))
        assertEquals(ContactMatch.Via.NUMBER, ContactMatch.match(max, event("\u202A+49 171 1234567\u202C")))
    }

    @Test
    fun `a tel person fits`() {
        val e = event("Incoming call", people = listOf(NotiPerson(uri = "tel:%2B491711234567")))
        assertEquals(ContactMatch.Via.NUMBER, ContactMatch.match(max, e))
        assertEquals("+491711234567", ContactMatch.telOf("tel:%2B491711234567"))
        assertEquals("+491711234567", ContactMatch.telOf("tel:+491711234567"))
    }

    @Test
    fun `a contact without numbers is not matched by a number`() {
        assertNull(ContactMatch.match(RuleContact(name = "Anna"), event("0171 1234567")))
    }

    // ------------------------------------------------------------------ links --

    @Test
    fun `the phone app's contact link fits whatever the title says`() {
        val link = "content://com.android.contacts/contacts/lookup/3789i1a2b3c4d.0r12-ABCDEF/42"
        val e = event("Mäxchen", people = listOf(NotiPerson(uri = link)))
        assertEquals(ContactMatch.Via.LINK, ContactMatch.match(max, e))
    }

    @Test
    fun `lookup keys are read from encoded links, with or without the id`() {
        assertEquals("0r1-A.B", ContactMatch.lookupKeyOf("content://com.android.contacts/contacts/lookup/0r1-A.B/7"))
        assertEquals("a b", ContactMatch.lookupKeyOf("content://com.android.contacts/contacts/lookup/a%20b"))
        assertNull(ContactMatch.lookupKeyOf("content://com.android.contacts/contacts/7"))
        assertNull(ContactMatch.lookupKeyOf("tel:123"))
    }

    @Test
    fun `a key sharing one linked part is the same contact`() {
        assertTrue(ContactMatch.sameLookupKey("3789i1a2b3c4d.0r12-ABCDEF", "0r12-ABCDEF"))
        assertTrue(ContactMatch.sameLookupKey("0r12-ABCDEF", "1234i99.0r12-ABCDEF"))
        assertFalse(ContactMatch.sameLookupKey("0r12-ABCDEF", "0r13-ABCDEF"))
        // ".." is a dot inside a part, not two parts
        assertFalse(ContactMatch.sameLookupKey("3789eab..cd", "cd"))
        assertTrue(ContactMatch.sameLookupKey("3789eab..cd", "3789eab..cd.0r5-X"))
    }

    @Test
    fun `another contact's link does not fit by itself`() {
        val other = "content://com.android.contacts/contacts/lookup/0r99-ERIKA/99"
        assertNull(ContactMatch.match(max, event("Erika Musterfrau", people = listOf(NotiPerson(uri = other)))))
    }

    // ------------------------------------------------------------------ calls --

    @Test
    fun `an answered call is not the contact calling`() {
        assertNotNull(ContactMatch.match(max, event("Max Mustermann", callType = 1)))
        val answered = event("Max Mustermann", "Ongoing call", callType = NotiEvent.CALL_ONGOING)
        assertNull(ContactMatch.match(max, answered.copy(audioMode = NotiEvent.MODE_IN_CALL)))
        assertNull(ContactMatch.match(max, answered.copy(chronometer = true)))
        // 0.4.0 took any "ongoing" CallStyle for answered; Samsung is said to ring that way (0.4.1)
        assertNotNull(ContactMatch.match(max, answered.copy(text = "Incoming call", audioMode = 0)))
    }

    // ---------------------------------------------------------------- picking --

    @Test
    fun `picking the same contact again adds the number and keeps one entry`() {
        val first = RuleContact(name = "Max Mustermann", numbers = listOf("+49 171 1234567"), lookupKey = "0r12-A")
        val again = RuleContact(name = "Max Mustermann", numbers = listOf("030 123456"), lookupKey = "0r12-A")
        val list = ContactMatch.add(listOf(first), again)
        assertEquals(1, list.size)
        assertEquals(listOf("+49 171 1234567", "030 123456"), list.single().numbers)
    }

    @Test
    fun `picking the same number twice does not repeat it, and a renamed contact takes the new name`() {
        val first = RuleContact(name = "Max", numbers = listOf("+49 171 1234567"), lookupKey = "0r12-A")
        val renamed = RuleContact(name = "Max Mustermann", numbers = listOf("0171 1234567"), lookupKey = "0r12-A")
        val list = ContactMatch.add(listOf(first), renamed)
        assertEquals(listOf(RuleContact(name = "Max Mustermann", numbers = listOf("+49 171 1234567"), lookupKey = "0r12-A")), list)
    }

    @Test
    fun `another contact is added next to it`() {
        val list = ContactMatch.add(listOf(max), RuleContact(name = "Erika", lookupKey = "0r13-E"))
        assertEquals(listOf("Max Mustermann", "Erika"), list.map { it.name })
    }
}
