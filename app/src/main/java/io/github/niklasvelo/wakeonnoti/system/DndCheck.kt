package io.github.niklasvelo.wakeonnoti.system

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.os.Build

/**
 * What Do Not Disturb does to an alarm (AutoAI task #1416). Android mutes what plays as an alarm,
 * AlarmService's sound and vibration, in two cases: total silence, and "priority only" with alarms
 * switched off (which Android 9 introduced). The alarm channel's "override Do Not Disturb"
 * (Notifications) changes neither; it only keeps the notification, with its Stop screen, from being
 * held back.
 *
 * Notification policy access ("Do Not Disturb access") is what lets the app set that override and
 * read the Do Not Disturb settings. Notification access includes it, so it is missing only while
 * that is off.
 *
 * Only constants of Android in it, which the compiler copies in: unit-tested.
 */
internal object DndCheck {
    enum class Result {
        OK,
        /** On now, in total silence. */
        TOTAL_SILENCE,
        /** On now, without letting alarms through. */
        BLOCKING,
        /** Alarms get through now, but the Do Not Disturb settings are set to block them. */
        SET_TO_BLOCK,
        /** No Do Not Disturb access: the app can neither tell nor override. */
        NO_ACCESS,
    }

    /**
     * @param sdk Build.VERSION.SDK_INT
     * @param access NotificationManager.isNotificationPolicyAccessGranted
     * @param filter NotificationManager.getCurrentInterruptionFilter
     * @param activeCategories Policy.priorityCategories in force now (a schedule or mode that is on
     *   brings its own), null if it could not be read
     * @param ownCategories the same of the user's Do Not Disturb settings, null if it could not be
     *   read (it takes [access])
     */
    fun of(sdk: Int, access: Boolean, filter: Int, activeCategories: Int?, ownCategories: Int?): Result = when {
        // what silences the alarm right now says more than the missing access
        filter == NotificationManager.INTERRUPTION_FILTER_NONE -> Result.TOTAL_SILENCE
        filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && blocksAlarms(sdk, activeCategories) -> Result.BLOCKING
        !access -> Result.NO_ACCESS
        blocksAlarms(sdk, ownCategories) -> Result.SET_TO_BLOCK
        else -> Result.OK
    }

    /** Whether a "priority only" policy mutes alarms. What could not be read counts as not. */
    @SuppressLint("InlinedApi")  // the constant is only looked at from Android 9 on
    private fun blocksAlarms(sdk: Int, categories: Int?) =
        sdk >= Build.VERSION_CODES.P && categories != null &&
            categories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS == 0
}
