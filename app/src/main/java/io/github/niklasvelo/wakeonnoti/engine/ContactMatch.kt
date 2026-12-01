package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.RuleContact
import io.github.niklasvelo.wakeonnoti.data.isNumberPrefix

/** Someone a notification is about, as the posting app declared them (Notification.Person, addPerson). */
data class NotiPerson(val name: String = "", val uri: String = "")

/**
 * Whether a notification is from a contact picked into a rule, or from a number typed into it.
 * No Android in here, so tests reach it.
 *
 * Signals, strongest first:
 * - **contact link**: the app names the contact itself, as a `content://com.android.contacts/contacts/lookup/…`
 *   person. Android's phone app does that for a caller it knows, so the name on screen does not matter.
 * - **number**: a `tel:` person, or the number in the title (a caller the app has no name for).
 *   A typed number ending in "*" is a prefix (area or country code): any number starting so fits.
 * - **name**: the contact's name in the title as whole words, ignoring case, or a person of that name.
 *   This is what most apps give (WhatsApp, Signal, SMS, calls): the name the phone has for the contact.
 *
 * Only the title, never the text, except for calls and missed calls: there the text is about the
 * caller too (some phone apps put the name or number there), while in a chat it is other people's words.
 * A call that is answered or outgoing ([NotiEvent.callConnected]) is not the contact calling.
 */
object ContactMatch {
    enum class Via(val label: String) {
        LINK("contact link"), NUMBER("number"), PREFIX("number prefix"), NAME("name")
    }

    fun match(c: RuleContact, e: NotiEvent): Via? {
        if (e.callConnected) return null
        for (p in e.people) {
            val key = lookupKeyOf(p.uri)
            if (key != null && c.lookupKey.isNotEmpty() && sameLookupKey(key, c.lookupKey)) return Via.LINK
            val tel = telOf(p.uri)
            if (tel != null) fits(c, tel)?.let { return it }
        }
        val shown = if (e.isCall || e.isMissedCall) listOf(e.title, e.text) else listOf(e.title)
        for (n in shown.flatMap { numbersIn(it) }) fits(c, n)?.let { return it }
        val names = listOf(c.name, c.altName).filter { it.isNotBlank() }
        val heard = shown + e.people.map { it.name } + e.people.mapNotNull { nameOf(it.uri) }
        if (names.any { name -> heard.any { nameIn(name, it) } }) return Via.NAME
        return null
    }

    /** How [number] fits one of [c]'s numbers: the same number, or one starting with a prefix of it. */
    private fun fits(c: RuleContact, number: String): Via? {
        for (n in c.numbers) {
            if (isNumberPrefix(n)) {
                if (startsWith(number, n)) return Via.PREFIX
            } else if (sameNumber(n, number)) {
                return Via.NUMBER
            }
        }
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

    /**
     * [contacts] with a typed [number] added, as an entry of its own; [prefix] makes it fit every
     * number that starts so. The same number (or prefix) twice is added once.
     */
    fun addNumber(contacts: List<RuleContact>, number: String, prefix: Boolean): List<RuleContact> {
        val entry = number.trim().trimEnd('*').trim() + if (prefix) "*" else ""
        val twice = contacts.any { c ->
            c.numbers.any { n ->
                // "030" and "+49 30" fit each other: the same prefix, written two ways
                if (prefix) isNumberPrefix(n) && startsWith(n, entry) && startsWith(entry, n)
                else !isNumberPrefix(n) && sameNumber(n, entry)
            }
        }
        return if (twice) contacts else contacts + RuleContact(name = "", numbers = listOf(entry))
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

    /**
     * A number written as country code and national number, the country code null when the number
     * has none ("0171 …", "171 …"). Leading zeros of the national part are dropped on both sides,
     * so "030 …" and "+49 30 …" agree, and so do Italy's "06 …" and "+39 06 …".
     */
    private data class Parsed(val country: String?, val national: String)

    private fun parse(s: String): Parsed {
        val t = clean(s).trim().trimEnd('*').trim()
        val d = digits(t)
        val p = when {
            t.startsWith("+") -> withCountry(d)
            d.startsWith("00") -> withCountry(d.substring(2))
            else -> Parsed(null, d)
        }
        return p.copy(national = p.national.trimStart('0'))
    }

    /** Splits off the country code: calling codes are prefix-free, 1 to 3 digits. */
    private fun withCountry(d: String): Parsed {
        if (d.isEmpty()) return Parsed(null, "")
        val length = when {
            d[0] == '1' || d[0] == '7' -> 1
            d.take(2) in TWO_DIGIT_COUNTRIES -> 2
            else -> 3
        }.coerceAtMost(d.length)
        return Parsed(d.take(length), d.substring(length))
    }

    /** Every two-digit country calling code (ITU-T E.164); 1 and 7 are the one-digit ones, all others have three. */
    private val TWO_DIGIT_COUNTRIES = setOf(
        "20", "27", "30", "31", "32", "33", "34", "36", "39", "40", "41", "43", "44", "45", "46", "47", "48", "49",
        "51", "52", "53", "54", "55", "56", "57", "58", "60", "61", "62", "63", "64", "65", "66",
        "81", "82", "84", "86", "90", "91", "92", "93", "94", "95", "98",
    )

    /** Whether [prefix] can start a number: a country code, an area code, or more. "0" alone is nothing. */
    fun validPrefix(prefix: String): Boolean = parse(prefix).let { it.country != null || it.national.isNotEmpty() }

    /**
     * Whether [number] starts with [prefix], however both are written: "+49 30", "0049 30" and
     * "030" all fit "030 1234567" and "+49 30 1234567". A prefix with a country code fits a number
     * without one ("0171 …": a call from within the country); one without fits the same digits
     * after any country code, as the phone's own country is not known here.
     */
    fun startsWith(number: String, prefix: String): Boolean {
        val p = parse(prefix)
        val n = parse(number)
        if (p.country == null && p.national.isEmpty()) return false
        if (n.country == null && n.national.isEmpty()) return false
        if (p.country != null && n.country != null && p.country != n.country) return false
        return n.national.startsWith(p.national)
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
