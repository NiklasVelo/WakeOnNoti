package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleContact
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A call notification from the listener to the rule, in the shapes phone apps send (0.4.1).
 *
 * Google's Phone is what the emulator showed (API 35, 2026-12-01, `adb emu gsm call`): ringing is
 * CallStyle incoming with an answer button and a full-screen intent on channel phone_incoming_call,
 * ONGOING_EVENT|FOREGROUND_SERVICE, category call; answered is the same key as CallStyle ongoing
 * with a timer on phone_ongoing_call. The audio mode (dumpsys audio) was MODE_RINGTONE while ringing,
 * MODE_NORMAL while ringing on a silent phone, MODE_IN_CALL once answered and from the first second
 * of dialling out. Samsung is not verified: it is said to post a ringing call as CallStyle "ongoing",
 * so the ways it might look are here.
 */
class CallPathTest {
    private val erika = RuleContact(name = "Erika Musterfrau", numbers = listOf("+1 650 555 0101"), lookupKey = "0r1-324C3A")
    private val link = "content://com.android.contacts/contacts/lookup/0r1-324C3A/1"

    private val googleRinging = NotiEvent(
        pkg = "com.google.android.dialer", appName = "Phone", title = "Erika Musterfrau", text = "Incoming call",
        key = "0|com.google.android.dialer|1|null|10132", ongoing = true, foregroundService = true,
        people = listOf(NotiPerson("Erika Musterfrau", link)), callType = NotiEvent.CALL_INCOMING,
        category = NotiEvent.CATEGORY_CALL, channel = "phone_incoming_call", fullScreen = true, answerable = true,
        audioMode = NotiEvent.MODE_RINGTONE,
    )
    private val googleAnswered = googleRinging.copy(
        text = "Ongoing call", callType = NotiEvent.CALL_ONGOING, channel = "phone_ongoing_call",
        fullScreen = false, answerable = false, chronometer = true, audioMode = NotiEvent.MODE_IN_CALL,
    )
    /** Calling Erika from this phone: the same "ongoing" CallStyle, never ringing. */
    private val googleOutgoing = googleAnswered.copy(key = "0|com.google.android.dialer|1|null|10132#out", text = "Dialing", chronometer = false)

    /** ... before which Google posts one without CallStyle, on the channel for ongoing calls (seen on the emulator). */
    private val googleOutgoingFirst = NotiEvent(
        pkg = "com.google.android.dialer", appName = "Phone", title = "(650) 555-0101", text = "Ongoing call",
        key = googleOutgoing.key, ongoing = true, foregroundService = true, people = listOf(NotiPerson("(650) 555-0101", "tel:6505550101")),
        category = NotiEvent.CATEGORY_CALL, channel = "phone_ongoing_call", audioMode = NotiEvent.MODE_IN_CALL,
    )

    /** Samsung, if its ringing "ongoing" call comes with a full-screen intent, as AOSP's in-call UI gives one. */
    private val samsungRinging = NotiEvent(
        pkg = "com.samsung.android.incallui", appName = "Call", title = "Erika Musterfrau", text = "Incoming call",
        key = "0|com.samsung.android.incallui|1|null|10050", ongoing = true, foregroundService = true,
        people = listOf(NotiPerson("Erika Musterfrau")), callType = NotiEvent.CALL_ONGOING,
        category = NotiEvent.CATEGORY_CALL, fullScreen = true, audioMode = NotiEvent.MODE_RINGTONE,
    )

    /** Samsung, if nothing in the notification says ringing: a silent phone, not in a call yet. */
    private val samsungBare = samsungRinging.copy(fullScreen = false, audioMode = 0)

    /** ... and the same notification once the call is answered, or when calling out. */
    private val samsungBareInCall = samsungBare.copy(audioMode = NotiEvent.MODE_IN_CALL)

    /** WhatsApp and older phone apps: category call, no CallStyle. */
    private val whatsapp = NotiEvent(
        pkg = "com.whatsapp", appName = "WhatsApp", title = "Erika Musterfrau", text = "Incoming voice call",
        key = "0|com.whatsapp|7|null|10200", ongoing = true, category = NotiEvent.CATEGORY_CALL,
    )

    private val contactRule = Rule(id = "erika", contacts = listOf(erika))
    private val catchAll = Rule(id = "all")

    // --------------------------------------------------- the skip option --

    @Test
    fun `with skip ongoing off, a ringing call fires a contact rule in every shape`() {
        for (e in listOf(googleRinging, samsungRinging, samsungBare, whatsapp)) {
            assertTrue(e.pkg, e.ongoing)
            assertTrue(e.pkg, Matcher.matches(contactRule, e))
            assertNull(e.pkg, Matcher.whyNot(contactRule, e))
        }
    }

    @Test
    fun `the option is read from the rule as stored, and a missing value is off`() {
        // what config.json holds is what the matcher uses: the editor shows and saves this same field
        val stored = Rule.fromJson(JSONObject(contactRule.copy(skipOngoing = false).toJson().toString()))
        assertFalse(stored.skipOngoing)
        assertTrue(Matcher.matches(stored, googleRinging))
        val written040 = JSONObject(contactRule.toJson().toString()).apply { remove("skipOngoing") }
        assertTrue(Matcher.matches(Rule.fromJson(written040), googleRinging))
    }

    @Test
    fun `with skip ongoing on, calls do not fire, and the log says why`() {
        val skipping = contactRule.copy(skipOngoing = true)
        for (e in listOf(googleRinging, samsungRinging, whatsapp)) {
            assertEquals("skips ongoing notifications", Matcher.whyNot(skipping, e))
        }
    }

    // ------------------------------------------------- ringing or not --

    @Test
    fun `what counts as ringing`() {
        assertTrue(googleRinging.ringing)
        assertTrue(samsungRinging.ringing)
        assertTrue(whatsapp.ringing)
        assertFalse(googleAnswered.ringing)
        assertFalse(googleOutgoing.ringing)
        assertFalse(googleOutgoingFirst.ringing)
        // Samsung's bare "ongoing" call: ringing until the phone is in a call, then not
        assertTrue(samsungBare.ringing)
        assertTrue(samsungBare.copy(audioMode = NotiEvent.MODE_RINGTONE).ringing)
        assertTrue(samsungBare.copy(audioMode = -1).ringing)
        assertFalse(samsungBareInCall.ringing)
        assertFalse(samsungBare.copy(audioMode = NotiEvent.MODE_IN_COMMUNICATION).ringing)
        assertFalse(samsungBare.copy(chronometer = true).ringing)
        // without CallStyle: a timer, a channel for ongoing calls, or the phone in a call says it is not ringing
        assertFalse(whatsapp.copy(chronometer = true).ringing)
        assertFalse(whatsapp.copy(channel = "outgoing_calls").ringing)
        assertFalse(whatsapp.copy(audioMode = NotiEvent.MODE_IN_COMMUNICATION).ringing)
        assertTrue(whatsapp.copy(channel = "voip_notification_15").ringing)
        // the channel alone already tells Google's first outgoing post, whatever the audio mode
        assertFalse(googleOutgoingFirst.copy(audioMode = 0).ringing)
        // a full-screen intent or an answer button outweighs all of that (a second call while in one)
        assertTrue(googleOutgoingFirst.copy(fullScreen = true).ringing)
        assertTrue(whatsapp.copy(chronometer = true, answerable = true).ringing)
        assertTrue(googleRinging.copy(audioMode = NotiEvent.MODE_IN_CALL).ringing)
        // and what is not a call is never ringing
        assertFalse(googleRinging.copy(category = "", callType = 0).ringing)
    }

    @Test
    fun `an answered or outgoing call does not fire a contact rule`() {
        for (e in listOf(googleAnswered, googleOutgoing, googleOutgoingFirst, samsungBareInCall)) {
            assertEquals(e.text, "an answered or outgoing call", Matcher.whyNot(contactRule, e))
        }
        // a rule for everything still sees them, as before
        assertTrue(Matcher.matches(catchAll, googleAnswered))
    }

    @Test
    fun `a screening call counts as the caller calling`() {
        assertTrue(Matcher.matches(contactRule, googleRinging.copy(callType = NotiEvent.CALL_SCREENING, answerable = false, fullScreen = false)))
    }

    @Test
    fun `the name or number in a call's text counts, as some phone apps put it there`() {
        val nameInText = samsungRinging.copy(title = "Incoming call", text = "Erika Musterfrau", people = emptyList())
        assertEquals(ContactMatch.Via.NAME, ContactMatch.match(erika, nameInText))
        val numberInText = nameInText.copy(text = "+1 650-555-0101")
        assertEquals(ContactMatch.Via.NUMBER, ContactMatch.match(erika, numberInText))
    }

    // -------------------------------------------------------- once per call --

    /** What RuleEngine does with one call's posts: which of [rules] fire for each, in order. */
    private fun run(posts: List<NotiEvent>, rules: List<Rule>, tracker: CallTracker = CallTracker()): List<List<String>> =
        posts.map { e ->
            tracker.answered(e)
            rules.filter { Matcher.matches(it, e) && !tracker.firedBefore(it.id, e) }.map { it.id }
                .onEach { tracker.fired(it, e) }
        }

    @Test
    fun `a call fires each rule once, however often it is updated`() {
        // Google's first post reached the listener redacted, then the real one, then answered
        val redacted = googleRinging.copy(title = "Phone", text = "Sensitive notification content hidden",
            people = emptyList(), callType = 0, fullScreen = false, answerable = false)
        val fired = run(listOf(redacted, googleRinging, googleRinging.copy(text = "Incoming call · HD"), googleAnswered),
            listOf(contactRule, catchAll))
        assertEquals(listOf(listOf("all"), listOf("erika"), emptyList(), emptyList()), fired)
    }

    @Test
    fun `Samsung's many updates fire once`() {
        for (ringing in listOf(samsungRinging, samsungBare)) {
            val updates = (1..5).map { ringing.copy(text = "Incoming call $it") } + samsungBareInCall.copy(chronometer = true)
            assertEquals(listOf(listOf("erika")) + List(5) { emptyList<String>() }, run(updates, listOf(contactRule)))
        }
    }

    @Test
    fun `calling out on Samsung fires no contact rule`() {
        val fired = run(listOf(samsungBareInCall, samsungBareInCall.copy(text = "00:01", chronometer = true)), listOf(contactRule))
        assertEquals(listOf(emptyList<String>(), emptyList()), fired)
    }

    @Test
    fun `the next call under the same key fires again once the last one is gone`() {
        val tracker = CallTracker()
        assertEquals(listOf(listOf("erika")), run(listOf(googleRinging), listOf(contactRule), tracker))
        tracker.forget(googleRinging.key)
        assertEquals(listOf(listOf("erika")), run(listOf(googleRinging), listOf(contactRule), tracker))
    }

    @Test
    fun `notifications that are not calls fire on every change, as before`() {
        val chat = NotiEvent(pkg = "com.whatsapp", appName = "WhatsApp", title = "Erika Musterfrau", text = "one", key = "chat")
        val player = NotiEvent(pkg = "com.example.player", appName = "Player", title = "Song", text = "a", key = "p",
            ongoing = true, foregroundService = true)
        val fired = run(listOf(chat, chat.copy(text = "two"), player, player.copy(text = "b")), listOf(contactRule, catchAll))
        assertEquals(listOf(listOf("erika", "all"), listOf("erika", "all"), listOf("all"), listOf("all")), fired)
    }

    // ------------------------------------------------------------- answered --

    @Test
    fun `answering a call that rang says so once`() {
        val t = CallTracker()
        assertFalse(t.answered(googleRinging))
        assertFalse(t.answered(googleRinging))
        assertTrue(t.answered(googleAnswered))
        assertFalse(t.answered(googleAnswered))
    }

    @Test
    fun `calling out fires no contact rule at any step, as the emulator showed`() {
        val fired = run(listOf(googleOutgoingFirst, googleOutgoingFirst.copy(title = "Erika Musterfrau",
            people = listOf(NotiPerson("Erika Musterfrau", link))), googleOutgoing, googleOutgoing.copy(text = "Ongoing call", chronometer = true)),
            listOf(contactRule, Rule(id = "prefix", contacts = listOf(RuleContact(name = "", numbers = listOf("+1 650*"))))))
        assertEquals(List(4) { emptyList<String>() }, fired)
    }

    @Test
    fun `a call that never rang is never answered, so an alarm it did not start is left alone`() {
        val t = CallTracker()
        assertFalse(t.answered(googleOutgoingFirst))
        assertFalse(t.answered(googleOutgoing))
        // Samsung calling out: before 0.4.1 every such "ongoing" update stopped the alarm of that key
        assertFalse(t.answered(samsungBareInCall))
        assertFalse(t.answered(samsungBareInCall.copy(text = "00:05", chronometer = true)))
    }

    @Test
    fun `Samsung's ringing call is answered when the phone is in it`() {
        for (ringing in listOf(samsungRinging, samsungBare)) {
            val t = CallTracker()
            assertFalse(t.answered(ringing))
            assertFalse(t.answered(ringing.copy(text = "still ringing")))
            assertTrue(t.answered(samsungBareInCall))
        }
    }

    @Test
    fun `a dismissed call is forgotten`() {
        val t = CallTracker()
        t.answered(googleRinging)
        t.forget(googleRinging.key)
        assertFalse(t.answered(googleAnswered))
    }

    @Test
    fun `the log names what a call carried`() {
        assertEquals(
            "Call: ringing · CallStyle incoming · answer button · full-screen · ongoing · foreground service · " +
                "category call · channel phone_incoming_call · phone ringing\nPeople: Erika Musterfrau (contact link)",
            googleRinging.callDetails(),
        )
        assertEquals(
            "Call: answered or outgoing · CallStyle ongoing · ongoing · foreground service · category call · channel none · " +
                "phone in a call\nPeople: Erika Musterfrau",
            samsungBareInCall.callDetails(),
        )
        assertEquals(
            "Call: ringing · no CallStyle · ongoing · category call · channel none\nPeople: none",
            whatsapp.copy(people = emptyList()).callDetails(),
        )
        assertEquals("Call: missed call", whatsapp.copy(category = NotiEvent.CATEGORY_MISSED_CALL).callDetails().substringBefore(" ·"))
    }
}
