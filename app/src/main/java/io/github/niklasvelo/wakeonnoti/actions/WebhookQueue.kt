package io.github.niklasvelo.wakeonnoti.actions

import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.AtomicFile
import android.util.Log
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.Moment
import io.github.niklasvelo.wakeonnoti.data.Store
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Webhooks on their way out ([Outbox]), kept in no_backup/webhook_queue.json until they got
 * through, were given up, or were dropped ([Delivery]). That file holds the headers and bodies
 * as sent, tokens included: it is never backed up, and it is deleted once nothing waits.
 *
 * A new call is saved first and then sent at once. What has to wait is sent by a timer while the
 * process lives, and by [WebhookJob] (a JobScheduler job that waits for a network and survives
 * the process and a restart) when it does not; whichever comes first sends, one call at a time.
 * Without a network nothing is tried and no attempt is counted: the job and a network callback
 * send as soon as one is back.
 *
 * Its times are [Moment]s ([Outbox]), and every run puts them on today's clocks ([Outbox.rebase]):
 * a clock set since does not count even after a reboot, where only the wall clock tells.
 */
@SuppressLint("StaticFieldLeak")  // [app] is the application context, which lives as long as the process
object WebhookQueue {
    private const val TAG = "WebhookQueue"
    const val FILE = "webhook_queue.json"
    /** Watchdog has 1. */
    private const val JOB_ID = 2
    /** Without a network: look again this often, in case Android does not say it is back. */
    private const val OFFLINE_RECHECK_MS = 60_000L
    /** The timer never fires sooner than this, so a slip in the clock cannot make it spin. */
    private const val MIN_TIMER_MS = 1_000L

    private lateinit var app: Context
    private lateinit var file: AtomicFile
    private val lock = Any()
    private var outbox = Outbox()

    /** Queues and saves; never waits for a server, so a new call is on disk at once. */
    private val io = Executors.newSingleThreadExecutor()
    /** Sends, one call at a time, and runs the timer. */
    private val sender = Executors.newSingleThreadScheduledExecutor()
    private val kickQueued = AtomicBoolean(false)
    private var timer: ScheduledFuture<*>? = null

    /** After Store.init: [now] needs its boot count. */
    fun init(context: Context) {
        app = context.applicationContext
        file = AtomicFile(File(app.noBackupFilesDir, FILE))
        val now = now()
        val loaded = load(now)
        synchronized(lock) {
            outbox = loaded
            // written at once: on today's clocks, and an older form ([Outbox.fromJson]) is read as of now only once
            loaded.rebase(now)
            if (!loaded.isEmpty()) save()
        }
        watchNetwork()
        // what waited when the process ended: the job may be far off, or never come (no network yet)
        if (!loaded.isEmpty()) kick()
    }

    /** Queues [call] and sends it as soon as it can. */
    internal fun add(call: PendingCall) {
        io.execute {
            val dropped = synchronized(lock) {
                outbox.add(call, now()).also { save() }
            }
            log(Delivery.report(dropped))
            kick()
        }
    }

    /**
     * One attempt at [call]; never throws. A redirect is followed for a GET only, which stays the
     * same request. A POST or PUT that Android follows after a 301, 302 or 303 arrives as a GET
     * without its body, and the answer to that would read as delivered.
     */
    internal fun attempt(call: PendingCall): Attempt = try {
        val r = Http.request(
            call.url, call.method, call.headers.toMap(), call.body?.toByteArray(Charsets.UTF_8),
            followRedirects = call.method == "GET",
        )
        Attempt.answer(r.code, r.retryAfter, r.location, r.date)
    } catch (e: Exception) {
        Attempt.failed(e, call)
    }

    /** Sends what is due, soon. Many calls in a row make one run. */
    fun kick() {
        if (kickQueued.compareAndSet(false, true)) {
            sender.execute {
                kickQueued.set(false)
                drain()
            }
        }
    }

    /** For [WebhookJob]: sends what is due, then [finished]. */
    internal fun runJob(finished: () -> Unit) {
        sender.execute { drain(finished) }
    }

    private fun drain(finished: (() -> Unit)? = null) {
        var offline = false
        try {
            log(Delivery.report(synchronized(lock) {
                val now = now()
                val moved = outbox.rebase(now)
                outbox.expire(now).also { if (moved || it.isNotEmpty()) save() }
            }))
            offline = !online()
            if (offline) return
            while (true) {
                val call = synchronized(lock) { outbox.next(now()) } ?: break
                val attempt = attempt(call)
                val outcome = synchronized(lock) { outbox.record(call, attempt, now()).also { save() } }
                if (outcome is Outbox.Outcome.Retrying) {
                    Log.i(TAG, "\"${call.rule}\": ${attempt.result}, attempt ${outcome.call.attempts}, next in ${outcome.delay} ms")
                }
                Delivery.report(outcome, now())?.let { log(listOf(it)) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "sending failed", e)
        } finally {
            // the job ends before it is scheduled anew: scheduling a running job's id would stop it
            finished?.let { runCatching(it) }
            schedule(offline)
        }
    }

    /**
     * The timer and the job for the next due call, or neither when nothing waits. Both wait by the
     * clock since boot (the timer on System.nanoTime), as the delay is measured ([Outbox.untilNext]).
     */
    private fun schedule(offline: Boolean) {
        val delay = synchronized(lock) { outbox.untilNext(now()) }
        timer?.cancel(false)
        timer = null
        val js = app.getSystemService(JobScheduler::class.java)
        try {
            if (delay == null) {
                js.cancel(JOB_ID)
                return
            }
            timer = sender.schedule(
                { kick() },
                if (offline) OFFLINE_RECHECK_MS else delay.coerceAtLeast(MIN_TIMER_MS),
                TimeUnit.MILLISECONDS,
            )
            js.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(app, WebhookJob::class.java))
                    .setMinimumLatency(if (offline) 0 else delay)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build()
            )
        } catch (e: Exception) {
            // the timer still runs while the process lives, and the next start sends what waits
            Log.w(TAG, "could not schedule", e)
        }
    }

    /**
     * A default network with internet, as far as Android says. Not "validated": a webhook to a
     * NAS in the LAN works on a Wi-Fi without internet. Android also gives no network to an app
     * that Doze or data saver keeps offline.
     */
    private fun online(): Boolean = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (e: Exception) {
        true  // cannot tell: try, the attempt will say
    }

    private fun watchNetwork() {
        try {
            app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (synchronized(lock) { !outbox.isEmpty() }) kick()
                    }
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "no network callback, the job and the timer still send", e)
        }
    }

    private fun load(now: Moment): Outbox {
        val text = try {
            String(file.readFully(), Charsets.UTF_8)
        } catch (_: FileNotFoundException) {
            return Outbox()
        } catch (e: Exception) {
            Log.e(TAG, "queue unreadable", e)
            return Outbox()
        }
        return try {
            Outbox.fromJson(JSONObject(text), now)
        } catch (e: Exception) {
            // no copy kept: it holds headers with tokens, and what it held cannot be sent anyway.
            // Nor the exception in logcat: org.json quotes the whole file in its message
            Log.e(TAG, "queue unreadable, dropping it (${e.javaClass.simpleName})")
            EventLog.error("Waiting webhooks lost", "The file of webhooks still to be sent could not be read.")
            file.delete()
            Outbox()
        }
    }

    /** Under [lock], so the file always ends at the newest state. Nothing waiting: no file. */
    private fun save() {
        if (outbox.isEmpty()) {
            file.delete()
            return
        }
        val out = try {
            file.startWrite()
        } catch (e: Exception) {
            Log.e(TAG, "cannot open the queue for writing", e)
            return
        }
        try {
            out.write(outbox.toJson().toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            Log.e(TAG, "queue write failed", e)
        }
    }

    private fun log(reports: List<Delivery.Report>) =
        reports.forEach { EventLog.add(it.kind, it.title, it.text) }

    private fun now() = Store.now()
}

/** Sends what waits once there is a network, also after the process ended or the phone restarted. */
class WebhookJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        WebhookQueue.runJob { jobFinished(params, false) }
        return true
    }

    // the run goes on and schedules the next one itself
    override fun onStopJob(params: JobParameters) = false
}
