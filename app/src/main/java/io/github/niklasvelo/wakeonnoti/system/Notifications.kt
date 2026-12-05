package io.github.niklasvelo.wakeonnoti.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.niklasvelo.wakeonnoti.BuildConfig
import io.github.niklasvelo.wakeonnoti.R
import io.github.niklasvelo.wakeonnoti.alarm.AlarmActivity
import io.github.niklasvelo.wakeonnoti.alarm.AlarmInfo
import io.github.niklasvelo.wakeonnoti.ui.MainActivity

object Notifications {
    /** The ringing alarm; silent, because AlarmService plays the sound itself. */
    const val CH_ALARM = "alarm"
    /** Used only when Android refused to start AlarmService from the background. */
    const val CH_FALLBACK = "alarm_fallback"
    const val CH_STATUS = "status"
    const val CH_INFO = "info"
    /** The listener is gone and ListenerDoctor could not bring it back, or the rules could not be loaded. */
    const val CH_PROBLEMS = "problems"

    const val ALARM_ID = 1
    const val FALLBACK_ID = 2
    const val KEEP_ALIVE_ID = 3
    const val INFO_ID = 4
    const val PROBLEM_ID = 5
    const val RULES_ID = 6

    /**
     * At every process start, and again when the listener connects: Android takes setBypassDnd only
     * from an app with Do Not Disturb access, which notification access includes, so the channels made
     * at the first start, before access was given, came out without it. It keeps Do Not Disturb from
     * holding back the notification; it does not make a muted alarm audible ([DndCheck]).
     */
    fun createChannels(c: Context) {
        val alarmAudio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(CH_ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A rule fired an alarm"
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            },
            NotificationChannel(CH_FALLBACK, "Alarms (fallback)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Rings when Android blocked the normal alarm from starting"
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), alarmAudio)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 600, 800)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            },
            NotificationChannel(CH_STATUS, "Background status", NotificationManager.IMPORTANCE_MIN).apply {
                description = "The keep-alive notification"
                setShowBadge(false)
            },
            NotificationChannel(CH_INFO, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A new version is available or was installed"
            },
            NotificationChannel(CH_PROBLEMS, "Problems", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "WakeOnNoti cannot see notifications or load its rules, so no alarm would fire"
            },
        ))
    }

    /**
     * When it is posted and cancelled: [OutageNotice]. "Access is off" that replaces a still showing
     * "can't see notifications" (the user is switching access off and on, as advised) makes no sound.
     */
    fun listenerDown(c: Context, noAccess: Boolean) = notify(c, PROBLEM_ID, NotificationCompat.Builder(c, CH_PROBLEMS)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle(if (noAccess) "Notification access for WakeOnNoti is off" else "WakeOnNoti can't see notifications")
        .setContentText("No alarm can fire until this is fixed. Tap to fix it.")
        .setContentIntent(openApp(c))
        .setAutoCancel(true)
        .setOnlyAlertOnce(noAccess)
        .build())

    fun cancelListenerDown(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(PROBLEM_ID)

    /** config.json could not be read (data/ConfigKeeper): posted at every start for as long as that is so. */
    fun rulesUnreadable(c: Context, canRestore: Boolean) = notify(c, RULES_ID, NotificationCompat.Builder(c, CH_PROBLEMS)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle("WakeOnNoti couldn't load your rules")
        .setContentText("No alarm can fire. Tap to " + if (canRestore) "restore them." else "import a backup.")
        .setContentIntent(openApp(c, MainActivity.EXTRA_SHOW_SETTINGS))
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .build())

    fun cancelRulesUnreadable(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(RULES_ID)

    /** [show]: one of MainActivity's EXTRA_*. Each has its own request code, or one's extra would replace another's. */
    private fun openApp(c: Context, show: String? = null) = PendingIntent.getActivity(
        c,
        when (show) {
            MainActivity.EXTRA_SHOW_UPDATE -> 1
            MainActivity.EXTRA_SHOW_SETTINGS -> 3  // 2 is the fallback alarm's
            else -> 0
        },
        Intent(c, MainActivity::class.java).apply { if (show != null) putExtra(show, true) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun keepAlive(c: Context): Notification = NotificationCompat.Builder(c, CH_STATUS)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle("Watching notifications")
        .setContentText("Keeps WakeOnNoti running so your rules fire")
        .setContentIntent(openApp(c))
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .build()

    /**
     * Rings in place of AlarmService when Android refused its foreground service (AlarmService.refused):
     * the fallback channel's alarm sound, repeated until it is opened or dismissed. Opening it starts
     * the real alarm. Full screen only where allowed: from Android 14 on, the user can take that away
     * (the system would show it as a heads-up notification then anyway).
     */
    fun fallbackAlarm(c: Context, info: AlarmInfo) {
        val open = PendingIntent.getActivity(
            c, 2,
            Intent(c, AlarmActivity::class.java).putExtras(info.toBundle()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(c, CH_FALLBACK)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(info.rule)
            .setContentText(info.summary)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .apply { if (canUseFullScreen(c)) setFullScreenIntent(open, true) }
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT  // repeat the sound until it is opened or dismissed
        notify(c, FALLBACK_ID, n)
    }

    fun cancelFallback(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(FALLBACK_ID)

    /** USE_FULL_SCREEN_INTENT is granted at install up to Android 13; from 14 on the user (or Play) can take it away. */
    private fun canUseFullScreen(c: Context): Boolean = Build.VERSION.SDK_INT < 34 ||
        runCatching { c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent() }.getOrDefault(true)

    fun updateAvailable(c: Context, version: String) = notify(c, INFO_ID, NotificationCompat.Builder(c, CH_INFO)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle("WakeOnNoti $version is available")
        .setContentText("Tap to install – your rules and settings stay")
        .setContentIntent(openApp(c, MainActivity.EXTRA_SHOW_UPDATE))
        .setAutoCancel(true)
        .build())

    fun updated(c: Context) = notify(c, INFO_ID, NotificationCompat.Builder(c, CH_INFO)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle("WakeOnNoti updated to ${BuildConfig.VERSION_NAME}")
        .setContentText("Your rules are still active. Tap to open.")
        .setContentIntent(openApp(c))
        .setAutoCancel(true)
        .build())

    private fun notify(c: Context, id: Int, n: Notification) {
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted; the status card in the app says so
        }
    }
}
