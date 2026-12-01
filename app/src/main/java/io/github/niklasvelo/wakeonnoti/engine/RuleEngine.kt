package io.github.niklasvelo.wakeonnoti.engine

import android.content.Context
import io.github.niklasvelo.wakeonnoti.actions.Webhook
import io.github.niklasvelo.wakeonnoti.alarm.AlarmInfo
import io.github.niklasvelo.wakeonnoti.alarm.AlarmService
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.LogKind
import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.data.Store

object RuleEngine {
    /** Same content under a different key within this window is one event (e.g. a phone + a watch copy). */
    private const val DUPLICATE_WINDOW_MS = 30_000L

    private val lastByKey = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 500
    }
    private val recent = LinkedHashMap<String, Long>()
    private val lastFired = HashMap<String, Long>()
    private val calls = CallTracker()

    /** The notifications already showing when the listener connects: a re-post of one is not news. */
    @Synchronized
    fun seed(events: List<NotiEvent>) {
        events.forEach { lastByKey[it.key] = it.fingerprint }
    }

    /** Dismissed or cancelled: the next post under this key is news even if it reads the same (a re-alert). */
    @Synchronized
    fun forget(key: String) {
        lastByKey.remove(key)
        calls.forget(key)
    }

    @Synchronized
    private fun isNew(e: NotiEvent): Boolean {
        val fp = e.fingerprint
        // apps update a showing notification on every small change (sorting, progress,
        // read state, a fresh timestamp); only a change in what it says is news
        if (lastByKey.put(e.key, fp) == fp) return false
        // a call is no copy of another one: someone calling twice in a row reads the same, all the
        // more when Android hides the number, and the first call's notification is gone by then
        if (e.isCall) return true
        recent.entries.removeAll { e.time - it.value > DUPLICATE_WINDOW_MS }
        if (recent.containsKey(fp)) return false
        recent[fp] = e.time
        return true
    }

    @Synchronized
    private fun cooledDown(rule: Rule, now: Long): Boolean {
        val last = lastFired[rule.id]
        if (rule.cooldownSec > 0 && last != null && now - last < rule.cooldownSec * 1000L) return false
        lastFired[rule.id] = now
        return true
    }

    fun onNotification(context: Context, e: NotiEvent) {
        answered(context, e)
        if (!isNew(e)) return
        val verdicts = Store.rules.map { it to verdict(it, e) }
        if (Store.settings.logNotifications) {
            // a call also says what it carried and what each rule made of it: no other way to see
            // what a phone app (Samsung's, WhatsApp) really sends, and why a rule did not fire
            val details = if (e.isCall || e.isMissedCall) {
                "\n\n" + e.callDetails() + verdicts.joinToString("") { (r, why) -> "\n“${r.label}”: ${why ?: "fires"}" }
            } else ""
            EventLog.add(LogKind.NOTIFICATION, listOf(e.appName, e.title).filter { it.isNotBlank() }.joinToString(": "), e.text + details, e.pkg)
        }
        verdicts.filter { it.second == null }.forEach { (rule, _) ->
            calls.fired(rule.id, e)
            fire(context, rule, e)
        }
    }

    /** Null when [rule] fires for [e] (and then counts it for the cooldown), else why not. */
    private fun verdict(rule: Rule, e: NotiEvent): String? {
        if (!rule.enabled) return "off"
        Matcher.whyNot(rule, e)?.let { return it }
        if (calls.firedBefore(rule.id, e)) return "fired for this call already"
        if (!cooledDown(rule, e.time)) return "cooldown"
        return null
    }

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

    fun fire(context: Context, rule: Rule, e: NotiEvent, test: Boolean = false) {
        val what = rule.actions.joinToString(", ") { describe(it) }.ifEmpty { "no actions" }
        // which contact and how: tells what an app gives about its sender, when one fires or not
        val from = if (test) null else Matcher.contact(rule, e)?.let { (c, via) -> "Contact: ${c.label} (by ${via.label})" }
        EventLog.add(
            LogKind.FIRED,
            (if (test) "Test: " else "") + "\"${rule.label}\" → $what",
            listOfNotNull(e.appName + ": " + e.title, from, e.text).filter { it.isNotBlank() }.joinToString("\n"),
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
}
