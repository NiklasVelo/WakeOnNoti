package io.github.niklasvelo.wakeonnoti.system

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import io.github.niklasvelo.wakeonnoti.engine.RuleEngine

/**
 * Android binds this once notification access is granted. The classic failure
 * of apps like this is the listener silently ending up unbound (process killed
 * by the OEM, a crash inside the callback, an update): from then on nothing
 * arrives. Hence: never throw out of a callback, and let [ListenerDoctor] check
 * the binding for real and repair it - see there for why a plain requestRebind
 * is not enough.
 */
class NotiListener : NotificationListenerService() {

    /**
     * Android hands a listener only what is posted while it is bound. What came while it was not -
     * the binding died, the process was killed, an update - shows now, and what was posted since
     * it was last surely connected goes through the rules (RuleEngine.onConnected, CatchUp).
     */
    override fun onListenerConnected() {
        // first: from here on the doctor sees this listener live and would move that time on
        val since = RuleEngine.connecting()
        instance = this
        Health.onConnected()
        ListenerDoctor.onConnected()
        // access may just have been given: now the alarm channels can override Do Not Disturb
        runCatching { Notifications.createChannels(this) }
            .onFailure { Log.w(TAG, "could not update the notification channels", it) }
        val active = try {
            activeNotifications?.mapNotNull { sbn ->
                if (!counts(sbn)) return@mapNotNull null
                // its post time, not now: how old it is decides whether it may still fire
                runCatching { NotiEvent.from(this, sbn).postedAt(sbn.postTime) }
                    .onFailure { Log.w(TAG, "could not read ${sbn.key}", it) }
                    .getOrNull()
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read active notifications", e)
            null
        }
        RuleEngine.onConnected(this, active, since)
    }

    override fun onListenerDisconnected() {
        RuleEngine.markLive(flush = true)  // connected until now: written exactly
        if (instance === this) instance = null
        Health.onDisconnected()
        ListenerDoctor.onDisconnected()
        EventLog.flush()  // the process may now go without another word: the log waits for nothing
    }

    override fun onDestroy() {
        EventLog.flush()  // as in onListenerDisconnected, should Android unbind without it
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val counts = counts(sbn)
            // before markLive, so that one write takes both times
            if (counts) Health.markNotification()
            // handed to us: the listener is live, and this one counts as seen even if skipped below
            RuleEngine.markLive()
            if (!counts) return
            RuleEngine.onNotification(this, NotiEvent.from(this, sbn))
        } catch (e: Exception) {
            Log.e(TAG, "notification handling failed", e)
            EventLog.error("Could not process a notification from ${sbn.packageName}", e.toString())
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        try {
            RuleEngine.markLive()
            RuleEngine.forget(sbn.key)
        } catch (e: Exception) {
            Log.e(TAG, "removal handling failed", e)
        }
    }

    private fun counts(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == packageName) return false  // our own alarm/status notifications
        // the bundle summary ("3 new messages") repeats its children, which arrive on their own.
        // A call is no bundle: should a phone app flag its call notification so, it still counts.
        return sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 ||
            sbn.notification.category == Notification.CATEGORY_CALL
    }

    companion object {
        private const val TAG = "NotiListener"

        @Volatile
        private var instance: NotiListener? = null

        /**
         * Whether Android really delivers to us right now - not what the last callback
         * said. The system checks the caller against its list of bound listeners on this
         * call and throws a SecurityException when it dropped us, so a binding that died
         * without onListenerDisconnected (OEM kills) shows up here too.
         */
        fun isLive(): Boolean {
            val l = instance ?: return false
            return try {
                l.currentInterruptionFilter != INTERRUPTION_FILTER_UNKNOWN
            } catch (_: RuntimeException) {  // SecurityException: "unknown notification listener"
                false
            }
        }
    }
}
