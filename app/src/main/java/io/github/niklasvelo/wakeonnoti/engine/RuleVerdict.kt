package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule

/**
 * Whether a rule fires for a notification that is news ([Dedupe]), and if not, why: what
 * [RuleEngine] asks about every rule. No Android in here, so tests reach it.
 */
object RuleVerdict {
    private const val FIRED_ALREADY = "fired for this call already"
    private const val COOLDOWN = "cooldown"

    /** Whether the rule of this verdict fits the notification: it fires, or has fired and holds back. */
    fun fits(verdict: String?) = verdict == null || verdict == FIRED_ALREADY || verdict == COOLDOWN

    /**
     * Null when [rule] fires for [e], else why not, in a few words for the log. [lastFired] says
     * when the rule of an id last fired, on the clock of [NotiEvent.elapsed] ([CatchUp.lastFired]);
     * it is asked only for a rule with a cooldown. [gaveUp] goes to [Matcher.whyNot].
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
        if (calls.firedBefore(rule.id, e)) return FIRED_ALREADY
        if (coolingDown(rule, e.elapsed, lastFired)) return COOLDOWN
        return null
    }

    /** [rule] fired less than its cooldown before [now]. */
    private fun coolingDown(rule: Rule, now: Long, lastFired: (String) -> Long?): Boolean {
        if (rule.cooldownSec <= 0) return false
        val last = lastFired(rule.id) ?: return false
        return now - last < rule.cooldownSec * 1000L
    }
}
