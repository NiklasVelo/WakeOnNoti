package io.github.niklasvelo.wakeonnoti.engine

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateUtils
import io.github.niklasvelo.wakeonnoti.actions.Webhook
import io.github.niklasvelo.wakeonnoti.alarm.AlarmInfo
import io.github.niklasvelo.wakeonnoti.alarm.AlarmService
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.data.Store

object RuleEngine {
    private val dedupe = Dedupe()
    private val calls = CallTracker()
    /** Store.prefs is there from App.onCreate on, before any listener callback can come. */
    private val catchUp by lazy { CatchUp(PrefsState(Store.prefs)) }

    /** The listener is connected and has been handed everything until now ([CatchUp.markLive]). */
    fun markLive() = catchUp.markLive()

    /**
     * The listener (re)connects: the time it was last surely connected before, held until
     * [onConnected] is done. The first thing it calls - see [CatchUp.connected].
     */
    fun connecting(): Long? = catchUp.connected()

    /**
     * The listener (re)connected. [active] is what shows now, each with its post time as
     * [NotiEvent.time], or null when Android would not say; [since] is from [connecting]. What came
     * after [since] goes through the rules if at most 30 minutes old ([CatchUp]); the rest is known,
     * so a re-post of it is no news.
     */
    fun onConnected(context: Context, active: List<NotiEvent>?, since: Long?) {
        try {
            if (active == null) {
                if (since != null) {
                    EventLog.error(
                        "Could not read the notifications showing after the listener reconnected",
                        "Any that came while it was disconnected fired nothing.",
                    )
                }
                return
            }
            val now = System.currentTimeMillis()
            val plan = catchUp.plan(active, since, now)
            dedupe.seed(plan.known + plan.tooOld)
            if (since == null || plan.replay.isEmpty() && plan.tooOld.isEmpty()) return
            val came = plan.replay.size + plan.tooOld.size
            EventLog.info(
                "$came notification${if (came == 1) "" else "s"} came while the listener was disconnected",
                "Last surely connected at ${time(context, since)}. " +
                    when {
                        plan.tooOld.isEmpty() -> "They went through the rules as if they had just come."
                        plan.replay.isEmpty() -> "They were older than 30 minutes and fired nothing."
                        else -> "${plan.replay.size} went through the rules as if they had just come; " +
                            "${plan.tooOld.size} were older than 30 minutes and fired nothing."
                    },
            )
            plan.tooOld.forEach { missed(context, it) }
            plan.replay.forEach { onNotification(context, it, caughtUp = true) }
        } finally {
            catchUp.caughtUp()
        }
    }

    /** Dismissed or cancelled: the next post under this key is news even if it reads the same (a re-alert). */
    fun forget(key: String) {
        dedupe.forget(key)
        calls.forget(key)
        catchUp.forget(key)
    }

    /** [caughtUp]: it came while the listener was disconnected, and its [NotiEvent.time] is its post time. */
    fun onNotification(context: Context, e: NotiEvent, caughtUp: Boolean = false) {
        answered(context, e)
        if (!dedupe.isNew(e)) return
        val verdicts = Store.rules.map { it to verdict(it, e) }
        if (Store.settings.logNotifications) {
            // a call also says what it carried and what each rule made of it: no other way to see
            // what a phone app (Samsung's, WhatsApp) really sends, and why a rule did not fire
            val details = if (e.isCall || e.isMissedCall) {
                "\n\n" + e.callDetails() + verdicts.joinToString("") { (r, why) -> "\n“${r.label}”: ${why ?: "fires"}" }
            } else ""
            val late = if (caughtUp) "\n\n" + lateNote(context, e) else ""
            EventLog.add(LogKind.NOTIFICATION, listOf(e.appName, e.title).filter { it.isNotBlank() }.joinToString(": "), e.text + details + late, e.pkg)
        }
        verdicts.filter { it.second == null }.forEach { (rule, _) ->
            calls.fired(rule.id, e)
            catchUp.fired(rule.id, e, e.time)
            fire(context, rule, e, caughtUp = caughtUp)
        }
    }

    /** Null when [rule] fires for [e], else why not. */
    private fun verdict(rule: Rule, e: NotiEvent): String? {
        if (!rule.enabled) return "off"
        Matcher.whyNot(rule, e)?.let { return it }
        if (calls.firedBefore(rule.id, e)) return "fired for this call already"
        if (coolingDown(rule, e.time)) return "cooldown"
        return null
    }

    /** From [CatchUp], so a cooldown holds across a restart of the process. */
    private fun coolingDown(rule: Rule, now: Long): Boolean {
        if (rule.cooldownSec <= 0) return false
        val last = catchUp.lastFired(rule.id) ?: return false
        return now - last < rule.cooldownSec * 1000L
    }

    /**
     * [e] came while the listener was disconnected and is too old to fire: the log says which rules
     * it would have fired, and it is given up for good ([CatchUp.gaveUp]).
     */
    private fun missed(context: Context, e: NotiEvent) {
        val rules = Store.rules.filter { it.enabled && Matcher.whyNot(it, e) == null }
        if (rules.isEmpty()) return
        catchUp.gaveUp(e)
        EventLog.add(
            LogKind.ERROR,
            "Missed while disconnected: " + rules.joinToString(", ") { "\"${it.label}\"" } + " did not fire",
            listOf(
                e.appName + ": " + e.title, e.text,
                "It came at ${time(context, e.time)}, while the listener was disconnected: " +
                    "what came then fires only up to 30 minutes later.",
            ).filter { it.isNotBlank() }.joinToString("\n"),
            e.pkg,
        )
    }

    private fun lateNote(context: Context, e: NotiEvent) =
        "Came at ${time(context, e.time)} while the listener was disconnected; caught up " +
            "${CatchUp.minutesOld(e, System.currentTimeMillis())} min later."

    /** As the log screen shows its entries: the time, and the date unless it is today. */
    private fun time(context: Context, at: Long): String = DateUtils.formatDateTime(
        context, at, DateUtils.FORMAT_SHOW_TIME or (if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_DATE),
    )

    /**
     * A call that rang an alarm was answered: whoever answered is awake, and the alarm would
     * otherwise go on beside the call. Only phone apps that keep the call's notification under one
     * key while it turns from ringing to not ([NotiEvent.ringing]: the phone now in a call, a timer,
     * CallStyle "ongoing" without answer button or full-screen intent), as Google's Phone does.
     */
    private fun answered(context: Context, e: NotiEvent) {
        if (!calls.answered(e)) return
        val ringing = AlarmService.current.value ?: return
        if (ringing.key != e.key) return
        AlarmService.stop(context)
        EventLog.add(LogKind.INFO, "Alarm stopped: the call was answered", "\"${ringing.rule}\" · ${e.appName}: ${e.title}", e.pkg)
    }

    fun fire(context: Context, rule: Rule, e: NotiEvent, test: Boolean = false, caughtUp: Boolean = false) {
        val what = rule.actions.joinToString(", ") { describe(it) }.ifEmpty { "no actions" }
        // which contact and how: tells what an app gives about its sender, when one fires or not
        val from = if (test) null else Matcher.contact(rule, e)?.let { (c, via) -> "Contact: ${c.label} (by ${via.label})" }
        EventLog.add(
            LogKind.FIRED,
            (if (test) "Test: " else "") + "\"${rule.label}\" → $what",
            listOfNotNull(e.appName + ": " + e.title, from, e.text, if (caughtUp) lateNote(context, e) else null)
                .filter { it.isNotBlank() }.joinToString("\n"),
            e.pkg,
        )
        for (action in rule.actions) {
            try {
                when (action) {
                    is RuleAction.Alarm -> AlarmService.start(context, AlarmInfo.of(rule, e, action))
                    is RuleAction.Webhook -> Webhook.send(action, rule.label, e)
                }
            } catch (ex: Exception) {
                EventLog.error("\"${rule.label}\": ${describe(action)} failed", ex.toString())
            }
        }
    }

    fun describe(a: RuleAction) = when (a) {
        is RuleAction.Alarm -> "Alarm"
        is RuleAction.Webhook -> "Webhook"
    }

    /** [CatchUp]'s memory, in this phone's own state (never in a backup, see [Store]). */
    private class PrefsState(private val p: SharedPreferences) : CatchUp.State {
        override fun getLong(key: String) = if (p.contains(key)) p.getLong(key, 0) else null
        override fun putLong(key: String, value: Long) = p.edit().putLong(key, value).apply()
        override fun getString(key: String): String? = p.getString(key, null)
        override fun putString(key: String, value: String) = p.edit().putString(key, value).apply()
    }
}
