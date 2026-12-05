package io.github.niklasvelo.wakeonnoti.system

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether [KeepAliveService] really runs, and why not (AutoAI task #1422). Up to 0.4.1 a refused
 * `startForegroundService` was a line in logcat only, and a refused `startForeground` ended the
 * process. Android has three ways of saying no, and all of them end up here:
 * - it throws, at either call (ForegroundServiceStartNotAllowedException from 12 on, a
 *   SecurityException for an app op);
 * - `startForeground` returns and does nothing, as for an app whose battery use is restricted;
 * - it takes the request and never starts the service.
 *
 * Whoever asks passes in what Android says about the service right now (`foreground`; null: it
 * could not be asked), so that [row] goes by what runs, and the rest only explains why nothing does.
 * Each kind of refusal goes to the log once, not again with every further try, until the service
 * has run or was switched off: one start can be refused in two ways, one after the other, and a
 * restart again. Main thread only. No Android in it: unit-tested.
 */
internal class KeepAliveStart(
    /** The wall clock, for "refused at". */
    private val now: () -> Long,
    private val report: Report,
) {
    interface Report {
        /** Android said no. [news]: the app's log does not have this yet. [cause]: what it threw, if it did. */
        fun refused(refusal: Refusal, cause: Exception?, news: Boolean)
        /** It runs after all, after the log said that it did not start. */
        fun recovered()
    }

    /** [kind] names the fault, [what] says it in a line. */
    data class Refusal(val kind: String, val what: String)

    sealed interface State {
        /** Switched off, or not asked for yet in this process. */
        data object Off : State
        /** Android took the request; the service has not shown its notification yet. */
        data object Starting : State
        data object Running : State
        data class Refused(val at: Long, val refusal: Refusal) : State
        /** It ran and ended, although nobody switched it off. */
        data object Ended : State
    }

    /** The service's line in the status list. */
    data class Row(val ok: Boolean, val title: String, val detail: String)

    private val mutable = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = mutable
    /** The kinds of refusal the log has already. */
    private val reported = mutableSetOf<String>()

    /**
     * Around `startForegroundService`, also while the service runs already. True: Android took the
     * request and the service is yet to come up, so look again after [START_LIMIT_MS] ([overdue]).
     */
    fun request(foreground: () -> Boolean?, startService: () -> Unit): Boolean {
        try {
            startService()
        } catch (e: Exception) {
            refused(refusal(e), e, runs = runs(foreground))
            return false
        }
        if (runs(foreground)) return false
        mutable.value = State.Starting
        return true
    }

    /**
     * Around `startForeground`, in onStartCommand. False: Android threw and nothing runs, so the
     * service has to end. A silently ignored call leaves it be: nothing is gained by stopping it.
     */
    fun promote(foreground: () -> Boolean?, startForeground: () -> Unit): Boolean {
        try {
            startForeground()
        } catch (e: Exception) {
            // refused although it is in the foreground already (a repeated call, or a sticky
            // restart, over which Android keeps it there): that one goes on
            val runs = runs(foreground)
            refused(refusal(e), e, runs)
            return runs
        }
        if (foreground() == false) refused(IGNORED, null, runs = false) else running()
        return true
    }

    /** [START_LIMIT_MS] after a [request] that Android took. */
    fun overdue(foreground: () -> Boolean?) {
        if (mutable.value != State.Starting || foreground() == true) return
        refused(NOT_STARTED, null, runs = false)
    }

    /** onDestroy. A start still pending stays pending: it may well be the old instance that goes. */
    fun destroyed() {
        if (mutable.value == State.Running) mutable.value = State.Ended
    }

    fun switchedOff() {
        mutable.value = State.Off
        reported.clear()
    }

    private fun runs(foreground: () -> Boolean?) = foreground() ?: (mutable.value == State.Running)

    private fun running() {
        mutable.value = State.Running
        if (reported.isNotEmpty()) report.recovered()
        reported.clear()
    }

    private fun refused(refusal: Refusal, cause: Exception?, runs: Boolean) {
        if (runs) {
            // nothing to tell the user: it is there
            report.refused(refusal, cause, news = false)
            running()
            return
        }
        mutable.value = State.Refused(now(), refusal)
        report.refused(refusal, cause, news = reported.add(refusal.kind))
    }

    companion object {
        /** How long a start that Android took may take to come up before it counts as failed. */
        const val START_LIMIT_MS = 30_000L
        private const val ROW_CHARS = 160
        private const val LOG_CHARS = 300

        val IGNORED = Refusal(
            "ignored",
            "Android ignored the request to run in the foreground, as it does while an app's battery use is restricted.",
        )
        val NOT_STARTED = Refusal(
            "not started",
            "Android took the request, but had not started the service ${START_LIMIT_MS / 1000} s later.",
        )

        const val LOG_TITLE = "Keep-alive service did not start"
        const val LOG_RECOVERED = "Keep-alive service is running now"

        fun logText(refusal: Refusal) = refusal.what +
            "\nWithout it Android may end WakeOnNoti in the background. Open WakeOnNoti and tap Start in the status list."

        /** What the status list shows; null: switched off, no line. [time] formats a wall clock time. */
        fun row(enabled: Boolean, state: State, foreground: Boolean?, time: (Long) -> String): Row? {
            if (!enabled) return null
            if (foreground ?: (state == State.Running)) return Row(true, "Keep-alive service running", "")
            if (state == State.Starting) return Row(true, "Keep-alive service starting…", "")
            val why = if (state is State.Refused) {
                "Android did not start it (${time(state.at)}): ${state.refusal.what.short(ROW_CHARS)}"
            } else {
                "Switched on, but it is not running."
            }
            return Row(
                false, "Keep-alive service not running",
                why + "\nTap Start. If that does not help, check Battery optimization and Background activity.",
            )
        }

        /**
         * The exception's class and message; the message names the service and the reason, nothing
         * else. Android writes the whole Intent into some, which would push the reason off the line.
         */
        fun refusal(e: Exception): Refusal {
            val kind = e.javaClass.simpleName.ifBlank { e.javaClass.name }
            val message = e.message?.replace(INTENT, "")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            return Refusal(kind, if (message.isEmpty()) kind else "$kind: ${message.short(LOG_CHARS)}")
        }

        private val INTENT = Regex(""" Intent \{[^}]*\}""")

        private fun String.short(max: Int) = if (length <= max) this else take(max) + "…"
    }
}
