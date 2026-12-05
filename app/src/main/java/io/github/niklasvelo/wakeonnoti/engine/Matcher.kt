package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.MatchField
import io.github.niklasvelo.wakeonnoti.data.MatchMode
import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleContact

val Rule.label get() = name.ifBlank { "Unnamed rule" }

object Matcher {
    /** One for all rules: it keeps count of what it gave up and what still runs. */
    private val guard = PatternGuard()

    fun matches(rule: Rule, e: NotiEvent): Boolean = whyNot(rule, e) == null

    /**
     * Why [rule] does not fit [e], in a few words for the log; null when it fits. [gaveUp] hears of
     * a pattern that was given up and so counted as no match ([PatternGuard]), and why.
     */
    fun whyNot(rule: Rule, e: NotiEvent, gaveUp: (pattern: String, why: String) -> Unit = { _, _ -> }): String? {
        if (rule.skipOngoing && (e.ongoing || e.foregroundService)) return "skips ongoing notifications"
        if (rule.apps.isNotEmpty() && e.pkg !in rule.apps) return "another app"
        if (rule.contacts.isNotEmpty() && contact(rule, e) == null) {
            return if (e.callConnected) "an answered or outgoing call" else "not from its contacts or numbers"
        }
        val hay = when (rule.field) {
            MatchField.TITLE -> e.title
            MatchField.TEXT -> e.text
            MatchField.ANYWHERE -> e.title + "\n" + e.text
        }
        rule.excludes.firstOrNull { contains(rule, hay, it) }?.let { return "contains “$it”" }
        val fits = when (rule.mode) {
            MatchMode.ANY -> rule.keywords.isEmpty() || rule.keywords.any { contains(rule, hay, it) }
            MatchMode.ALL -> rule.keywords.all { contains(rule, hay, it) }
            // never regex.containsMatchIn here: a pattern must not hang the listener
            MatchMode.REGEX -> rule.keywords.isEmpty() || rule.keywords.any { p ->
                val regex = pattern(rule, p)
                regex != null && guard.found(regex, hay) { why -> gaveUp(p, why) }
            }
        }
        return if (fits) null else "its words are not in it"
    }

    /** The first of the rule's contacts that [e] is from, and how that showed; null if none. */
    fun contact(rule: Rule, e: NotiEvent): Pair<RuleContact, ContactMatch.Via>? =
        rule.contacts.firstNotNullOfOrNull { c -> ContactMatch.match(c, e)?.let { c to it } }

    /** null for an invalid pattern; the editor shows the error, matching just skips it. */
    fun pattern(rule: Rule, p: String): Regex? = runCatching { Regex(p, options(rule)) }.getOrNull()

    private fun options(rule: Rule) =
        if (rule.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)

    private fun contains(rule: Rule, hay: String, word: String): Boolean =
        if (rule.wholeWord) {
            // letters/digits on either side mean it is part of a longer word ("wake" in "awake")
            Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(word) + "(?![\\p{L}\\p{N}_])", options(rule))
                .containsMatchIn(hay)
        } else {
            hay.contains(word, ignoreCase = !rule.caseSensitive)
        }
}
