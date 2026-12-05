package io.github.niklasvelo.wakeonnoti.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import androidx.core.content.IntentCompat
import io.github.niklasvelo.wakeonnoti.BuildConfig
import io.github.niklasvelo.wakeonnoti.actions.Http
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.Moment
import io.github.niklasvelo.wakeonnoti.data.Store
import io.github.niklasvelo.wakeonnoti.system.Health
import io.github.niklasvelo.wakeonnoti.system.Notifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import android.util.Log
import java.io.IOException
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Same flow as UmAi's hub updater: fetch a manifest {version, file, url, sha256,
 * size, notes}, compare versions as integer tuples, download, verify the sha256,
 * then hand the APK to PackageInstaller. The update is in place (same package,
 * same signing key), so rules and settings in filesDir survive untouched. Without
 * an https address and a matching sha256 nothing is installed ([ApkDownload]).
 *
 * The manifest is release/version.json in the GitHub repo, written by
 * scripts/publish.ps1 next to the APK it describes.
 */
object Updater {
    /** [urls] are mirrors of the same APK, tried in order. */
    data class Release(val version: String, val urls: List<String>, val sha256: String, val size: Long, val notes: String)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val percent: Int) : State

        /** Handed to Android. [asked]: Android wants the user to confirm it in its own prompt. */
        data class Installing(val release: Release, val asked: Boolean = false) : State
        data class Failed(val message: String, val release: Release?) : State
    }

    private const val TAG = "Updater"
    /** The last check that got an answer, as a [Moment] (AutoAI task #1434). */
    private const val KEY_CHECKED = "updateChecked"
    /** The same by the wall clock alone, as 0.4.1 and older kept it: read until the next check writes [KEY_CHECKED]. */
    private const val KEY_CHECKED_BEFORE = "updateCheckedAt"
    private const val KEY_NOTIFIED = "updateNotified"
    internal const val BACKGROUND_EVERY_MS = 6 * 3600_000L

    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState

    /** The install handed to Android, until its result comes or the updater stops waiting for it. */
    private val watch = InstallWatch()

    /** The session Android asked the user about, and its prompt: to put on screen once the app is. */
    @Volatile private var prompt: Pair<Int, Intent>? = null

    /** Gives up on [watch]'s attempt when no result came in time. */
    private var timer: ScheduledFuture<*>? = null

    /** MainActivity is resumed. From Android 10 on, only then may the app start the prompt. */
    @Volatile private var onScreen = false

    private fun now() = SystemClock.elapsedRealtime()

    val currentVersion get() = BuildConfig.VERSION_NAME.substringBefore('-')

    fun isNewer(candidate: String, current: String = currentVersion): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun parse(v: String): List<Int>? =
        v.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: return null }

    /**
     * Blocking. The CDN in front of raw.githubusercontent.com caches for up to 5 minutes and
     * ignores query strings (tested: every `?t=` variant was a cache HIT), so [fresh] does not
     * actually bypass it - a new release can take that long to show up. Kept as a harmless hint.
     */
    private fun fetch(fresh: Boolean): Release {
        val manifestUrl = BuildConfig.UPDATE_MANIFEST_URL + if (fresh) "?t=${System.currentTimeMillis()}" else ""
        val r = Http.request(manifestUrl)
        if (r.code != 200) throw IOException("update server answered HTTP ${r.code}")
        return parseManifest(r.body, BuildConfig.UPDATE_MANIFEST_URL)
    }

    /**
     * The release the manifest [body] describes; throws if it is none. A manifest without any
     * address means its "file" next to [manifestUrl].
     */
    internal fun parseManifest(body: String, manifestUrl: String): Release {
        val o = JSONObject(body)
        // "urls" lists mirrors, raw.githubusercontent.com first: github.com and its release
        // downloads have no IPv6 address, so on IPv6-only mobile data they do not even resolve
        val urls = LinkedHashSet<String>()
        o.optJSONArray("urls")?.let { arr -> (0 until arr.length()).forEach { urls += arr.optString(it) } }
        urls += o.optString("url")
        urls.remove("")
        if (urls.isEmpty()) urls += URL(URL(manifestUrl), o.optString("file")).toString()
        return Release(
            version = o.getString("version"),
            urls = urls.toList(),
            sha256 = o.optString("sha256").lowercase(),
            size = o.optLong("size"),
            notes = o.optString("notes"),
        )
    }

    /** From the UI. [quiet]: an automatic check on app start, which shows nothing unless there is an update. */
    fun check(quiet: Boolean = false) {
        val s = mutableState.value
        if (s is State.Checking || s is State.Downloading || s is State.Installing) return
        if (quiet && s !is State.Idle) return
        worker.execute {
            if (!quiet) mutableState.value = State.Checking
            mutableState.value = try {
                val r = fetch(fresh = !quiet)
                checked(Store.now())
                if (isNewer(r.version)) State.Available(r) else if (quiet) State.Idle else State.UpToDate
            } catch (e: Exception) {
                if (quiet) State.Idle else State.Failed("Could not check for updates: ${e.message ?: e}", null)
            }
        }
    }

    /** From the watchdog job, at most every 6 h ([backgroundDue]); notifies once per new version. Blocking. */
    fun backgroundCheck(c: Context) {
        if (BuildConfig.DEBUG) return
        val now = Store.now()
        val p = Store.prefs
        val before = if (p.contains(KEY_CHECKED_BEFORE)) runCatching { p.getLong(KEY_CHECKED_BEFORE, 0) }.getOrNull() else null
        if (!backgroundDue(lastChecked(p.getString(KEY_CHECKED, null), before), now)) return
        val r = runCatching { fetch(fresh = false) }.getOrNull() ?: return
        checked(now)
        if (!isNewer(r.version)) return
        val s = mutableState.value
        if (s is State.Idle || s is State.UpToDate) mutableState.value = State.Available(r)
        if (Store.prefs.getString(KEY_NOTIFIED, "") != r.version) {
            Notifications.updateAvailable(c, r.version)
            Store.prefs.edit().putString(KEY_NOTIFIED, r.version).apply()
        }
    }

    /** A check got an answer [at]: the next background one is 6 hours later. The old form goes. */
    private fun checked(at: Moment) =
        Store.prefs.edit().putString(KEY_CHECKED, at.toJson().toString()).remove(KEY_CHECKED_BEFORE).apply()

    /**
     * The last check that got an answer: what [checked] kept ([kept]), else what 0.4.1 and older kept
     * by the wall clock alone ([before]), which counts as one before this boot ([Moment.byWallClock]).
     * Null: none, or nothing readable.
     */
    internal fun lastChecked(kept: String?, before: Long?): Moment? =
        Moment.parse(kept) ?: before?.takeIf { it > 0 }?.let(Moment::byWallClock)

    /**
     * Whether the background check is due at [now]: 6 hours after the [last] one, as long as a
     * rule's cooldown ([Moment.ageAt]). By the wall clock alone, a clock set back a day held it for a
     * day and 6 hours (AutoAI task #1434); now within a boot the clock since boot counts, and after a
     * reboot (or from what an older version kept) it is due 6 hours after the boot at the latest.
     */
    internal fun backgroundDue(last: Moment?, now: Moment): Boolean =
        last == null || last.ageAt(now) >= BACKGROUND_EVERY_MS

    fun install(c: Context) {
        val known = when (val s = mutableState.value) {
            is State.Available -> s.release
            is State.Failed -> s.release
            else -> null
        } ?: return
        val app = c.applicationContext
        if (!Health.canInstall(app)) {
            // one-time: "Install unknown apps" for WakeOnNoti; the button works once that is on
            c.startActivity(Health.installSettings(app))
            return
        }
        worker.execute {
            mutableState.value = State.Downloading(known, 0)
            // re-read the manifest: a retry must not reuse URLs that already failed, and the
            // channel may have been fixed or moved on to a newer version since the check
            val release = runCatching { fetch(fresh = true) }.getOrNull()?.takeIf { isNewer(it.version) } ?: known
            try {
                val apk = download(app, release)
                // what an earlier attempt left waiting (a prompt nobody answered, a process that
                // died meanwhile): Android keeps such sessions for 3 days and allows an app 50
                for (id in Installer.leftovers(app)) {
                    watch.abandoning(id)
                    Installer.abandon(app, id)
                }
                prompt = null
                mutableState.value = State.Installing(release)
                // an update without a prompt ends this process during the install
                EventLog.flush(waitMs = 2_000)
                Installer.install(app, apk) { id -> watch.started(id, now()) }
                armTimer(app)
            } catch (e: Exception) {
                watch.giveUp()?.let { Installer.abandon(app, it) }
                fail("Update failed: ${e.message ?: e}", release)
            }
        }
    }

    private fun fail(message: String, release: Release?) {
        mutableState.value = State.Failed(message, release)
        EventLog.error(message)
    }

    /**
     * MainActivity resumed. An install that ended without a result, or waited past the limit, is
     * offered again; a prompt Android asked for while the app was away goes up now. Then the
     * quiet check.
     */
    fun appShown(c: Context) {
        onScreen = true
        val app = c.applicationContext
        val a = watch.attempt
        if (a != null) {
            when (watch.onOpen(Installer.isAlive(app, a.sessionId), now())) {
                InstallWatch.OnOpen.NONE, InstallWatch.OnOpen.WAIT -> Unit
                InstallWatch.OnOpen.SHOW_PROMPT -> putUpPrompt(app)
                InstallWatch.OnOpen.GONE -> offerAgain(GONE_TITLE, GONE_TEXT)
                InstallWatch.OnOpen.TIMED_OUT -> {
                    Installer.abandon(app, a.sessionId)
                    offerAgain(TIMED_OUT_TITLE, TIMED_OUT_TEXT)
                }
            }
        }
        check(quiet = true)
    }

    fun appHidden() {
        onScreen = false
    }

    /** The panel's button: Android's prompt for the install on screen again. The app is on screen. */
    fun showPrompt(c: Context) {
        val app = c.applicationContext
        val id = prompt?.first ?: return
        if (!Installer.isAlive(app, id)) {
            if (watch.onOpen(sessionAlive = false, now()) == InstallWatch.OnOpen.GONE) offerAgain(GONE_TITLE, GONE_TEXT)
            return
        }
        putUpPrompt(app)
    }

    private fun putUpPrompt(app: Context) {
        val (id, intent) = prompt ?: return
        val how = watch.shown(id, now()) ?: return
        if (startPrompt(app, intent, how)) armTimer(app)
    }

    /**
     * The installer's prompt for this session is started in the installer's own task. With
     * NEW_TASK alone, a task still holding the prompt of an earlier session (left with Home, its
     * session abandoned since) only came to the front (START_TASK_TO_FRONT: the same intent, its
     * extras do not count); the new session got no prompt, and "Cancel" there went to the old one.
     * Seen on the emulator, API 35. So a session's first prompt clears that task.
     */
    private fun startPrompt(app: Context, intent: Intent, how: InstallWatch.Show): Boolean = try {
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK
        if (how == InstallWatch.Show.FIRST) flags = flags or Intent.FLAG_ACTIVITY_CLEAR_TASK
        app.startActivity(Intent(intent).addFlags(flags))
        true
    } catch (e: Exception) {
        // no installer app to confirm in: nothing the user could do would finish this one
        Log.w(TAG, "cannot start the install prompt", e)
        val release = installing()
        watch.giveUp()?.let { Installer.abandon(app, it) }
        prompt = null
        fail("Update failed: Android's install prompt could not be opened", release)
        false
    }

    private fun installing() = (mutableState.value as? State.Installing)?.release

    private const val GONE_TITLE = "did not finish"
    private const val GONE_TEXT = "Android no longer had the install and gave no answer."
    private const val TIMED_OUT_TITLE = "was stopped"
    private val TIMED_OUT_TEXT = "Android's install prompt was not answered within ${InstallWatch.LIMIT_MS / 60_000} minutes."

    /** The attempt is over without a result: the update is offered as it was before the tap. */
    private fun offerAgain(title: String, text: String) {
        stopTimer()
        prompt = null
        val release = installing()
        mutableState.value = afterNoResult(mutableState.value)
        if (release != null) EventLog.info("Update to ${release.version} $title", "$text Tap Install update to try again.")
    }

    /** The state once an install ended without a result: its release is offered again, if still newer. */
    internal fun afterNoResult(s: State): State {
        val release = (s as? State.Installing)?.release ?: return s
        return if (isNewer(release.version)) State.Available(release) else State.Idle
    }

    /**
     * The state after a final result of a session ([failure] null: success), or null to leave it.
     * A success needs nothing: Android has stopped this process to replace it.
     */
    internal fun afterResult(s: State, whose: InstallWatch.Whose, failure: String?): State? {
        if (failure == null) return null
        return when (whose) {
            // the updater abandoned it itself and has moved on
            InstallWatch.Whose.ABANDONED -> null
            InstallWatch.Whose.CURRENT -> State.Failed(failure, (s as? State.Installing)?.release)
            // an earlier process's install, or one given up as gone just before its result came;
            // a check or an install now running is not to be overwritten by it
            InstallWatch.Whose.OTHER -> when (s) {
                is State.Checking, is State.Downloading, is State.Installing -> null
                is State.Available -> State.Failed(failure, s.release)
                is State.Failed -> State.Failed(failure, s.release)
                State.Idle, State.UpToDate -> State.Failed(failure, null)
            }
        }
    }

    /**
     * From [InstallReceiver]: what Android says about [sessionId]. [confirm]: its prompt, with
     * [PackageInstaller.STATUS_PENDING_USER_ACTION].
     */
    internal fun answered(c: Context, sessionId: Int, status: Int, message: String?, confirm: Intent?) {
        val app = c.applicationContext
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // the system "Do you want to update this app?" prompt. Android sends this without the
            // right to start an activity from the background: from Android 10 on it goes up only
            // while the app is on screen, else the next time the app is opened
            val canShow = confirm != null && (onScreen || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
            if (!watch.asked(sessionId, shown = canShow || confirm == null, now())) return
            val release = installing()
            if (release != null) mutableState.value = State.Installing(release, asked = true)
            if (confirm == null) {
                // nothing to put up; the timer gives up on it
                Log.w(TAG, "session $sessionId asks for the user without a prompt")
            } else {
                prompt = sessionId to confirm
                if (canShow) startPrompt(app, confirm, InstallWatch.Show.FIRST)
                // its tap opens the app, which puts the prompt up
                else if (release != null) Notifications.updateAvailable(app, release.version)
            }
            armTimer(app)
            return
        }
        val whose = watch.ended(sessionId)
        if (whose == InstallWatch.Whose.CURRENT) {
            stopTimer()
            prompt = null
        }
        val failure = when (status) {
            PackageInstaller.STATUS_SUCCESS -> null  // the installer is about to restart us
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Update cancelled"
            else -> "Install failed: ${message ?: "status $status"}"
        }
        Log.i(TAG, "session $sessionId ($whose): ${failure ?: "installed"}")
        val next = afterResult(mutableState.value, whose, failure) ?: return
        mutableState.value = next
        if (failure != null) EventLog.error(failure)
    }

    /** Gives up on the attempt once it waited past the limit; looks again whenever that moved. */
    @Synchronized
    private fun armTimer(app: Context) {
        timer?.cancel(false)
        val due = watch.dueAt() ?: return
        timer = worker.schedule({
            val id = watch.expire(now())
            if (id == null) {
                armTimer(app)  // the prompt went up again meanwhile, or the attempt is over
            } else {
                Installer.abandon(app, id)
                offerAgain(TIMED_OUT_TITLE, TIMED_OUT_TEXT)
            }
        }, (due - now()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun stopTimer() {
        timer?.cancel(false)
        timer = null
    }

    /** The release's APK, checked by [ApkDownload]; its exception's message is for the user. */
    private fun download(c: Context, r: Release): File = ApkDownload.fetch(
        release = r,
        dir = File(c.cacheDir, "update"),
        load = Http::download,
        onPercent = { mutableState.value = State.Downloading(r, it) },
        onFailure = { url, e -> Log.w(TAG, "download from $url failed", e) },
    )
}

/** An app may replace itself only with an APK signed by the same key - which is what keeps the data. */
object Installer {
    /**
     * Commits [apk] as an update of this app; [beforeCommit] gets the session's id before Android
     * can answer for it (on the main thread, through [InstallReceiver]).
     *
     * From Android 12 on it asks for no prompt: Android then installs without one if the app
     * updates itself, holds UPDATE_PACKAGES_WITHOUT_USER_ACTION (a normal permission, so only from
     * the first version that declares it on) and the new APK targets a recent enough API level; no
     * other store owns its updates, and it is not the same update again within 30 s. Otherwise
     * Android asks as before (`computeUserActionRequirement` in AOSP's PackageInstallerSession).
     */
    fun install(c: Context, apk: File, beforeCommit: (sessionId: Int) -> Unit) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = PendingIntent.getBroadcast(
                    c, id, Intent(c, InstallReceiver::class.java).putExtra(PackageInstaller.EXTRA_SESSION_ID, id),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,  // the system fills in the status
                )
                beforeCommit(id)
                session.commit(status.intentSender)
            }
        } catch (e: Exception) {
            abandon(c, id)  // or it waits in Android for 3 days
            throw e
        }
    }

    /** This app's own sessions Android still keeps: earlier updates that never ended. */
    fun leftovers(c: Context): List<Int> =
        runCatching { c.packageManager.packageInstaller.mySessions.map { it.sessionId } }.getOrDefault(emptyList())

    /** Ends [sessionId]; a committed one reports "aborted" to [InstallReceiver]. */
    fun abandon(c: Context, sessionId: Int) {
        try {
            c.packageManager.packageInstaller.abandonSession(sessionId)
        } catch (e: Exception) {
            Log.i("Installer", "session $sessionId not abandoned: $e")  // ended already
        }
    }

    /** Whether Android still has [sessionId] (an ended one is gone). If it cannot tell, it counts as there: the time limit ends it. */
    fun isAlive(c: Context, sessionId: Int): Boolean =
        runCatching { c.packageManager.packageInstaller.getSessionInfo(sessionId) != null }.getOrDefault(true)
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        Updater.answered(
            c,
            sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1),
            status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
            message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java),
        )
    }
}
