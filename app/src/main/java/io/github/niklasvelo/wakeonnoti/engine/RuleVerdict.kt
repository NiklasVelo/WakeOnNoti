package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule

/**
 * Whether a rule fires for a notification that is news ([Dedupe]), and if not, why: what
 * [RuleEngine] asks about every rule. No Android in here, so tests reach it.
 */
object RuleVerdict {
    /**
     * Null when [rule] fires for [e], else why not, in a few words for the log. [lastFired] says
     * when the rule of an id last fired; it is asked only for a rule with a cooldown. [gaveUp] goes
     * to [Matcher.whyNot].
     */
    fun whyNot(
        rule: Rule,
        e: NotiEvent,
        calls: CallTracker,
        gaveUp: (pattern: String, why: String) -> Unit = { _, _ -> },
        lastFired: (ruleId: String) -> Long?,
    ): String? {
        if (!rule.enabled) return "off"
        Matcher.whyNot(rule, e, gaveUp)?.let { return it }
        if (calls.firedBefore(rule.id, e)) return "fired for this call already"
        if (coolingDown(rule, e.time, lastFired)) return "cooldown"
        return null
    }

    /** [rule] fired less than its cooldown before [now]. */
    private fun coolingDown(rule: Rule, now: Long, lastFired: (String) -> Long?): Boolean {
        if (rule.cooldownSec <= 0) return false
        val last = lastFired(rule.id) ?: return false
        return now - last < rule.cooldownSec * 1000L
    }
}
