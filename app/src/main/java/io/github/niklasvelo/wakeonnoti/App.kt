package io.github.niklasvelo.wakeonnoti

import android.app.Application
import io.github.niklasvelo.wakeonnoti.actions.WebhookQueue
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.Store
import io.github.niklasvelo.wakeonnoti.system.AutoAiCleanup
import io.github.niklasvelo.wakeonnoti.system.KeepAliveService
import io.github.niklasvelo.wakeonnoti.system.ListenerDoctor
import io.github.niklasvelo.wakeonnoti.system.Notifications
import io.github.niklasvelo.wakeonnoti.system.Watchdog

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)  // first: Store reports there what it took out of an old config, or could not read
        flushLogOnCrash()
        Store.init(this)
        WebhookQueue.init(this)  // after the log: it reports there what it dropped
        Notifications.createChannels(this)
        if (Store.unreadable.value) Notifications.rulesUnreadable(this, canRestore = Store.restorable.value != null)
        AutoAiCleanup.run(this)
        ListenerDoctor.start(this)
        Watchdog.schedule(this)
        KeepAliveService.sync(this)
    }

    /**
     * UI_HIDDEN: the app was on screen and nothing holds the process any more (Android sends it only
     * then, not on Home while the listener is bound), or memory is short. A process nothing holds is
     * frozen 10 s later and may be killed while frozen: the log goes first.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        EventLog.flush()
    }

    /** A crash ends the process: what the log still holds goes out first, then Android's handler. */
    private fun flushLogOnCrash() {
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            EventLog.flush(waitMs = 1_000)
            android?.uncaughtException(thread, e)
        }
    }
}
