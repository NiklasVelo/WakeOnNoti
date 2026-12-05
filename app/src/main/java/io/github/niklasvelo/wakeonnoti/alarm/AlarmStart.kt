package io.github.niklasvelo.wakeonnoti.alarm

/**
 * How [AlarmService] starts an alarm, without Android in it (unit-tested); [Steps] is the Android side.
 *
 * Android may refuse the foreground service at `startForeground` even after it let
 * `startForegroundService` through: ForegroundServiceStartNotAllowedException from 12 on (a start
 * from the background, on 15 also a mediaPlayback service started from BOOT_COMPLETED), a
 * SecurityException (an app op, the service type's permission from 14 on). Thrown out of
 * `onStartCommand` it would end the process, and the notification listener with it. So a refused
 * alarm rings through the fallback notification instead, and the service ends; one that rings
 * already goes on under its own notification. In AOSP (15) all of these are thrown after the
 * system stopped waiting for `startForeground`, so ending the service then does not bring the
 * "did not then call startForeground" crash.
 */
internal class AlarmStart(private val steps: Steps) {
    interface Steps {
        /** startForeground with the alarm's notification; throws when Android refuses it. */
        fun foreground()
        /** Refused with nothing ringing: the fallback notification and the log entry. */
        fun fallback(e: Exception)
        /** Refused while an alarm rings already: that one goes on, under its own notification. */
        fun keepRinging(e: Exception)
        /** Ends this start request (`stopSelf(startId)`): nothing else holds the service. */
        fun end()
        /** (Re)takes the wake lock for [ms]; a second trigger renews it, it never adds up. */
        fun holdAwake(ms: Long)
        /** [first]: sound and vibration begin. Otherwise they go on, and only what is shown changes. */
        fun ring(first: Boolean)
        /** (Re)starts the countdown to the auto-stop; null: rings until stopped. */
        fun autoStop(ms: Long?)
    }

    /** False when it rings through the fallback notification instead, and the service was ended. */
    fun start(autoStopMin: Int, ringing: Boolean): Boolean {
        val refused = try {
            steps.foreground()
            null
        } catch (e: Exception) {
            e
        }
        if (refused != null) {
            if (!ringing) {
                try {
                    steps.fallback(refused)
                } finally {
                    steps.end()
                }
                return false
            }
            steps.keepRinging(refused)
        }
        steps.holdAwake(wakeLockMs(autoStopMin))
        steps.ring(first = !ringing)
        // a second trigger while ringing restarts the countdown, with its own rule's minutes
        steps.autoStop(autoStopMs(autoStopMin))
        return true
    }

    companion object {
        /** How long the wake lock outlasts the auto-stop, which runs on the main thread's clock. */
        const val WAKE_LOCK_SLACK_MS = 60_000L

        /**
         * The longest the wake lock is held: for an alarm that rings until stopped, and the most for
         * one that stops by itself. It only bounds a lock nobody released; the process ending
         * releases it too, and a playing sound keeps the phone awake by itself (the audio server
         * holds its own lock while it plays).
         */
        const val WAKE_LOCK_MAX_MS = 12 * 60 * 60_000L

        /** When the alarm stops by itself; null when it rings until stopped (0, or less in a hand-edited file). */
        fun autoStopMs(autoStopMin: Int): Long? = if (autoStopMin > 0) autoStopMin * 60_000L else null

        /** The alarm's own length and [WAKE_LOCK_SLACK_MS], at most [WAKE_LOCK_MAX_MS]. */
        fun wakeLockMs(autoStopMin: Int): Long =
            autoStopMs(autoStopMin)?.let { minOf(it + WAKE_LOCK_SLACK_MS, WAKE_LOCK_MAX_MS) } ?: WAKE_LOCK_MAX_MS

        /**
         * The log entry's text when Android refused the alarm's foreground service. The exception's
         * message names the service and the reason, nothing of the notification that fired.
         */
        fun refusedNote(e: Exception, notificationsOn: Boolean): String {
            val why = listOfNotNull(e.javaClass.simpleName.ifBlank { e.javaClass.name }, e.message?.take(300)).joinToString(": ")
            return "Android refused the alarm: $why\n" +
                if (notificationsOn) "It rings through a notification instead. Turn off battery optimization for WakeOnNoti (see Settings)."
                else "Notifications for WakeOnNoti are off, so the notification that would ring instead cannot show either. Allow them in Settings."
        }
    }
}
