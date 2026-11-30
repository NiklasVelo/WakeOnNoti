package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.RuleContact

/** Someone a notification is about, as the posting app declared them (Notification.Person, addPerson). */
data class NotiPerson(val name: String = "", val uri: String = "")

/**
 * Whether a notification is from a contact picked into a rule. No Android in here, so tests reach it.
 *
 * Signals, strongest first:
 * - **contact link**: the app names the contact itself, as a `content://com.android.contacts/contacts/lookup/…`
 *   person. Android's phone app does that for a caller it knows, so the name on screen does not matter.
 * - **number**: a `tel:` person, or the number in the title (a caller the app has no name for).
 * - **name**: the contact's name in the title as whole words, ignoring case, or a person of that name.
 *   This is what most apps give (WhatsApp, Signal, SMS, calls): the name the phone has for the contact.
 *
 * A call that is already answered (CallStyle "ongoing") is not the contact calling.
 */
object ContactMatch {
    enum class Via(val label: String) { LINK("contact link"), NUMBER("number"), NAME("name") }

    /** Notification.CallStyle.CALL_TYPE_ONGOING. */
    const val CALL_ONGOING = 2

    fun match(c: RuleContact, e: NotiEvent): Via? {
        if (e.callType == CALL_ONGOING) return null
        for (p in e.people) {
            val key = lookupKeyOf(p.uri)
            if (key != null && c.lookupKey.isNotEmpty() && sameLookupKey(key, c.lookupKey)) return Via.LINK
            val tel = telOf(p.uri)
            if (tel != null && c.numbers.any { sameNumber(it, tel) }) return Via.NUMBER
        }
        if (c.numbers.isNotEmpty() && numbersIn(e.title).any { n -> c.numbers.any { sameNumber(it, n) } }) return Via.NUMBER
        val names = listOf(c.name, c.altName).filter { it.isNotBlank() }
        val heard = listOf(e.title) + e.people.map { it.name } + e.people.mapNotNull { nameOf(it.uri) }
        if (names.any { name -> heard.any { nameIn(name, it) } }) return Via.NAME
        return null
    }

    /**
     * [contacts] with [picked] added; picking a contact that is already there adds the number
     * picked to it (one pick brings one number) and takes its current name.
     */
    fun add(contacts: List<RuleContact>, picked: RuleContact): List<RuleContact> {
        val i = contacts.indexOfFirst { sameContact(it, picked) }
        if (i < 0) return contacts + picked
        val old = contacts[i]
        val numbers = old.numbers + picked.numbers.filter { n -> old.numbers.none { sameNumber(it, n) } }
        return contacts.toMutableList().also {
            it[i] = picked.copy(numbers = numbers, lookupKey = picked.lookupKey.ifEmpty { old.lookupKey })
        }
    }

    private fun sameContact(a: RuleContact, b: RuleContact) =
        if (a.lookupKey.isNotEmpty() && b.lookupKey.isNotEmpty()) sameLookupKey(a.lookupKey, b.lookupKey)
        else a.name.isNotEmpty() && a.name.equals(b.name, ignoreCase = true)

    // ------------------------------------------------------------------ names --

    /** Bidi marks and isolates: apps wrap names and numbers in them, and they would split a match. */
    private val BIDI = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")

    /** Any run of spaces, the no-break kinds included (Java's \s alone does not take those). */
    private const val SPACE = "[\\s\\u00A0\\u2007\\u202F]+"

    private fun clean(s: String) = s.replace(BIDI, "")

    /** [name] in [hay] as whole words ("Anna" not in "Annalena"), ignoring case and spacing. */
    fun nameIn(name: String, hay: String): Boolean {
        val words = clean(name).split(Regex(SPACE)).filter { it.isNotEmpty() }
        if (words.isEmpty() || hay.isBlank()) return false
        val pattern = words.joinToString(SPACE) { Regex.escape(it) }
        return Regex("(?<![\\p{L}\\p{N}_])$pattern(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
            .containsMatchIn(clean(hay))
    }

    // ---------------------------------------------------------------- numbers --

    /** Runs of digits that look like a phone number: at least 7 digits, with the usual separators. */
    private val NUMBER = Regex("(?<![\\d+])\\+?\\d[\\d \u00A0\\-()/.]{5,}\\d(?!\\d)")

    fun numbersIn(text: String): List<String> =
        NUMBER.findAll(clean(text)).map { it.value }.filter { digits(it).length >= 7 }.toList()

    private fun digits(s: String) = s.replace("(0)", "").filter { it in '0'..'9' }

    /**
     * The same phone number however it is written: "+49 171 1234567", "0171 1234567",
     * "0049 1711234567". At least the last 7 digits must agree, and what stands before them may
     * only be a trunk "0" or a country code, the same one if both have one.
     */
    fun sameNumber(a: String, b: String): Boolean {
        val x = digits(a)
        val y = digits(b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        var common = 0
        while (common < x.length && common < y.length && x[x.length - 1 - common] == y[y.length - 1 - common]) common++
        if (common < 7) return false
        val px = prefix(x.dropLast(common)) ?: return false
        val py = prefix(y.dropLast(common)) ?: return false
        return px.isEmpty() || py.isEmpty() || px == py
    }

    /** "" for nothing or a trunk "0", the country code for one, null for anything else. */
    private fun prefix(p: String): String? {
        val s = p.removePrefix("00")
        return when {
            s.isEmpty() || s == "0" -> ""
            s.length <= 3 && s[0] != '0' -> s
            else -> null
        }
    }

    // ------------------------------------------------------------------- uris --

    /** The number of a "tel:" person, null for anything else. */
    fun telOf(uri: String): String? {
        if (!uri.startsWith("tel:", ignoreCase = true)) return null
        return decode(uri.substring(4).substringBefore(';').substringBefore('?')).takeIf { it.isNotBlank() }
    }

    /** The name of a "name:" person (Notification.Builder.addPerson allows it), null for anything else. */
    fun nameOf(uri: String): String? {
        if (!uri.startsWith("name:", ignoreCase = true)) return null
        return decode(uri.substring(5)).takeIf { it.isNotBlank() }
    }

    /** The lookup key of a "content://com.android.contacts/contacts/lookup/<key>[/<id>]" person. */
    fun lookupKeyOf(uri: String): String? {
        val marker = "/contacts/lookup/"
        val at = uri.indexOf(marker)
        if (at < 0 || !uri.startsWith("content://com.android.contacts", ignoreCase = true)) return null
        val key = uri.substring(at + marker.length).substringBefore('/').substringBefore('?')
        return decode(key).takeIf { it.isNotBlank() }
    }

    /**
     * Two lookup keys of one contact. A key joins one part per linked raw contact (Google account,
     * SIM, phone) with "."; it changes when contacts are linked or unlinked, the parts mostly do not.
     * A "." inside a part is written "..", so those do not split.
     */
    fun sameLookupKey(a: String, b: String): Boolean = a == b || parts(a).any { it in parts(b) }

    private fun parts(key: String): Set<String> {
        val out = mutableSetOf<String>()
        val part = StringBuilder()
        var i = 0
        while (i < key.length) {
            val ch = key[i]
            when {
                ch == '.' && i + 1 < key.length && key[i + 1] == '.' -> { part.append(".."); i++ }
                ch == '.' -> { out += part.toString(); part.clear() }
                else -> part.append(ch)
            }
            i++
        }
        out += part.toString()
        return out.filter { it.isNotEmpty() }.toSet()
    }

    /** Percent-decoding without turning "+" into a space (a number's "+" must survive). */
    private fun decode(s: String): String {
        if ('%' !in s) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            val hex = if (ch == '%' && i + 2 < s.length && s[i + 1].isHex() && s[i + 2].isHex()) {
                s.substring(i + 1, i + 3).toInt(16)
            } else null
            if (hex != null) {
                bytes.write(hex)
                i += 3
            } else {
                bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return bytes.toString("UTF-8")
    }

    private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
