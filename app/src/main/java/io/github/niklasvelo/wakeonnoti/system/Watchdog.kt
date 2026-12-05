package io.github.niklasvelo.wakeonnoti.system

import android.app.ActivityManager
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.niklasvelo.wakeonnoti.BuildConfig
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.Store
import io.github.niklasvelo.wakeonnoti.update.Updater
import java.util.concurrent.ConcurrentHashMap

object Watchdog {
    internal const val TAG = "Watchdog"
    // JobScheduler ids are the app's, not a class's: one id given twice replaces the other job.
    // 1 this watchdog, 2 the webhook queue (actions/WebhookQueue), 3 the check after a disconnect.
    private const val JOB_ID = 1
    /** The one-shot check after a disconnect ([checkLater]). */
    internal const val CHECK_JOB_ID = 3
    private const val PERIOD_MS = 15 * 60 * 1000L

    fun schedule(c: Context) {
        val js = c.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_ID) != null) return  // rescheduling would restart its period
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(c, WatchdogJob::class.java))
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
        )
    }

    /**
     * A check in [delayMs] that holds the process while it runs, as [ListenerDoctor.onDisconnected]
     * asks for: its own delayed check runs only if the process, its listener gone, is still alive
     * and not frozen by then. One at a time: scheduling it anew would stop one that is running.
     */
    fun checkLater(c: Context, delayMs: Long) {
        try {
            val js = c.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(CHECK_JOB_ID) != null) return  // one waits or runs already
            js.schedule(
                JobInfo.Builder(CHECK_JOB_ID, ComponentName(c, WatchdogJob::class.java))
                    .setMinimumLatency(delayMs)
                    .build()
            )
        } catch (e: Exception) {
            Log.w(TAG, "could not schedule a check", e)
        }
    }

    /** How the hold of a job or of the boot broadcast ended ([CheckHold]), for logcat. */
    internal fun logHold(what: String, outcome: CheckHold.Outcome, startedAt: Long, limitMs: Long) {
        if (outcome == CheckHold.Outcome.TIMED_OUT) {
            Log.w(TAG, "$what: the check took over ${limitMs / 1000} s, finished without it")
        } else {
            Log.i(TAG, "$what: $outcome after ${SystemClock.elapsedRealtime() - startedAt} ms")
        }
    }
}

/**
 * Runs the doctor's check (and, every 15 minutes, the update check) and tells Android it is done
 * only once that check and its repair are over ([CheckHold]): from then on Android may freeze or
 * kill the process, and a repair it ran into would stop halfway.
 */
class WatchdogJob : JobService() {
    /** By job id: the periodic watchdog and [Watchdog.checkLater]'s check may run at once. */
    private val holds = ConcurrentHashMap<Int, CheckHold>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId
        val hold = CheckHold(LIMIT_MS, { what, e -> Log.w(Watchdog.TAG, "job $id: $what failed", e) }) {
            jobFinished(params, false)
        }
        holds[id] = hold
        val startedAt = SystemClock.elapsedRealtime()
        Thread({
            val outcome = hold.run(
                // the doctor's own 2-minute check stops when Android freezes or kills the
                // process; this job is what wakes it again
                check = { done -> ListenerDoctor.checkThen(done = done) },
                alongside = { if (id != Watchdog.CHECK_JOB_ID) Updater.backgroundCheck(applicationContext) },
            )
            holds.remove(id, hold)
            Watchdog.logHold("job $id", outcome, startedAt, LIMIT_MS)
        }, "watchdog-job-$id").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        holds.remove(params.jobId)?.stop()
        return true
    }

    private companion object {
        /**
         * A repair takes up to ~20 s, and as long again if it waits behind one already running.
         * Android stops a job after 10 minutes at the latest.
         */
        const val LIMIT_MS = 2 * 60_000L
    }
}

/**
 * Boot and app updates both leave the listener unbound until Android gets around to it.
 * The broadcast stays open until the doctor's check and its repair are over ([CheckHold]).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        KeepAliveService.sync(c)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            EventLog.info("Updated to ${BuildConfig.VERSION_NAME}")
            // the installer closed the app; give the user a way back in
            Notifications.updated(c)
        }
        // App.onCreate already started the doctor; this makes sure it looks once the
        // system had its chance to bind the listener by itself - and holds the process until then
        val pending = goAsync()
        val startedAt = SystemClock.elapsedRealtime()
        Thread({
            val hold = CheckHold(LIMIT_MS, { what, e -> Log.w(Watchdog.TAG, "boot check: $what failed", e) }) {
                pending.finish()
            }
            val outcome = hold.run(check = { done -> ListenerDoctor.checkThen(ListenerDoctor.GRACE_MS, done) })
            Watchdog.logHold("boot check", outcome, startedAt, LIMIT_MS)
        }, "boot-check").start()
    }

    private companion object {
        /**
         * Android calls a broadcast that is held 60 s an ANR (BOOT_COMPLETED and
         * MY_PACKAGE_REPLACED are background broadcasts; foreground ones get 10 s). The check
         * takes up to [ListenerDoctor.GRACE_MS] for the system's own bind plus ~20 s of repair.
         */
        const val LIMIT_MS = 45_000L
    }
}

/**
 * Optional: a foreground service keeps the process (and with it the listener)
 * from being killed by aggressive OEM battery managers. Costs a permanent,
 * silent notification. Whether it runs, and why not, is [KeepAliveStart]'s to say.
 */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Store.settings.keepAlive) {
            stopSelf()
            return START_NOT_STICKY
        }
        val goesOn = starts.promote({ isForeground(this) }) {
            ServiceCompat.startForeground(
                this, Notifications.KEEP_ALIVE_ID, Notifications.keepAlive(this),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        }
        if (!goesOn) {
            // refused: thrown out of here it would end the process, the listener with it
            stopSelf(startId)
            return START_NOT_STICKY
        }
        ListenerDoctor.checkSoon(ListenerDoctor.GRACE_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        starts.destroyed()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KeepAlive"
        private val main = Handler(Looper.getMainLooper())
        /** The look at a start Android took, [KeepAliveStart.START_LIMIT_MS] later. */
        private var overdue: Runnable? = null

        internal val starts = KeepAliveStart(System::currentTimeMillis, object : KeepAliveStart.Report {
            override fun refused(refusal: KeepAliveStart.Refusal, cause: Exception?, news: Boolean) {
                Log.w(TAG, "could not start: ${refusal.what}", cause)
                if (news) EventLog.error(KeepAliveStart.LOG_TITLE, KeepAliveStart.logText(refusal))
            }

            override fun recovered() = EventLog.info(KeepAliveStart.LOG_RECOVERED)
        })

        /**
         * Starts or stops it as the setting says. Android may refuse a start from the background;
         * the next app start or boot tries again, as does Start in the status list.
         */
        fun sync(c: Context) {
            overdue?.let(main::removeCallbacks)
            val app = c.applicationContext
            if (Store.settings.keepAlive) {
                val pending = starts.request({ isForeground(app) }) {
                    ContextCompat.startForegroundService(c, Intent(c, KeepAliveService::class.java))
                }
                if (pending) {
                    overdue = Runnable { starts.overdue { isForeground(app) } }
                        .also { main.postDelayed(it, KeepAliveStart.START_LIMIT_MS) }
                }
            } else {
                starts.switchedOff()
                c.stopService(Intent(c, KeepAliveService::class.java))
            }
        }

        /** Whether Android runs it in the foreground right now; null if it cannot be asked. */
        @Suppress("DEPRECATION")  // deprecated for other apps' services; an app's own are still listed
        internal fun isForeground(c: Context): Boolean? = runCatching {
            c.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
                .any { it.foreground && it.service.className == KeepAliveService::class.java.name }
        }.getOrNull()
    }
}
