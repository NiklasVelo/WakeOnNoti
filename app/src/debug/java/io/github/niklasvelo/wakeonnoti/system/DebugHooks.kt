package io.github.niklasvelo.wakeonnoti.system

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.util.Log
import io.github.niklasvelo.wakeonnoti.alarm.AlarmInfo
import io.github.niklasvelo.wakeonnoti.alarm.AlarmService

/**
 * Debug builds only - for testing ListenerDoctor on an emulator:
 *   adb shell am broadcast -a drop_listener -n <pkg>/io.github.niklasvelo.wakeonnoti.system.DebugHooks
 * unbinds the listener the way the system would, without touching notification access.
 *
 * `-a alarm_slow_start` starts a test alarm, then holds the main thread (`--el hold_ms`, 8 s) before the
 * service gets its start: `adb shell appops set <pkg> START_FOREGROUND deny` run meanwhile makes Android
 * refuse `startForeground` after it let `startForegroundService` through (AlarmStart, AutoAI task #1415).
 */
class DebugHooks : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.action) {
            "drop_listener" -> if (Build.VERSION.SDK_INT >= 34) {
                NotificationListenerService.requestUnbind(ComponentName(c, NotiListener::class.java))
                Log.i("DebugHooks", "listener dropped")
            }
            // the second repair step on its own, to watch the system react in logcat
            "nudge" -> {
                Health.nudge(c)
                Log.i("DebugHooks", "nudged")
            }
            "alarm_slow_start" -> {
                AlarmService.start(c, AlarmInfo(rule = "Debug alarm", app = "DebugHooks", title = "slow start", text = ""))
                Log.i("DebugHooks", "alarm started, holding the main thread")
                Thread.sleep(intent.getLongExtra("hold_ms", 8_000L))
                Log.i("DebugHooks", "main thread free")
            }
        }
    }
}
