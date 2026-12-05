package io.github.niklasvelo.wakeonnoti.update

/**
 * The install handed to Android's PackageInstaller, followed until it ends: whether its prompt
 * still has to be put on screen, when the updater stops waiting for it, and whose result a status
 * broadcast brings. No Android in it, so the unit tests reach it; [Updater] keeps one. Times are
 * `SystemClock.elapsedRealtime()`.
 *
 * Why: Android hands "the user has to confirm" to [InstallReceiver] without the right to start an
 * activity from the background (`setPendingIntentBackgroundActivityLaunchAllowed(false)` in
 * AOSP's PackageInstallerSession). With the app not on screen the prompt never appeared, no result
 * ever came, and the updater stayed at "Installing" - with no button, and without looking for
 * updates again - until the process ended, which with a bound notification listener can be days.
 */
internal class InstallWatch(private val limitMs: Long = LIMIT_MS) {
    /**
     * [since]: the commit, or the last time the prompt was put on screen. [asked]: Android wants
     * the user to confirm. [shown]: the prompt was put on screen since it asked.
     */
    data class Attempt(val sessionId: Int, val since: Long, val asked: Boolean = false, val shown: Boolean = false)

    /** What the app coming on screen does about the attempt. */
    enum class OnOpen {
        /** nothing is being installed */
        NONE,

        /** it is underway, or its prompt is on screen or was: leave it */
        WAIT,

        /** Android asked while the app was not on screen: put the prompt up now */
        SHOW_PROMPT,

        /** Android has no such session any more and no result came: offer the update again */
        GONE,

        /** no result within the limit: abandon the session, offer the update again */
        TIMED_OUT,
    }

    /** Whose final result a status broadcast brings. */
    enum class Whose {
        /** the attempt's: it ends here */
        CURRENT,

        /** a session the updater abandoned itself: its "aborted" says nothing new */
        ABANDONED,

        /** one this process did not start or stopped following (an earlier process, a session gone before its result) */
        OTHER,
    }

    var attempt: Attempt? = null
        @Synchronized get
        private set

    /** Newest last; as many as Android lets an app keep open (50) and then some. */
    private val abandoned = ArrayDeque<Int>()

    /** [sessionId] is about to be committed. An attempt still followed is given up. */
    @Synchronized
    fun started(sessionId: Int, now: Long) {
        attempt?.let { if (it.sessionId != sessionId) remember(it.sessionId) }
        attempt = Attempt(sessionId, now)
    }

    /**
     * Android asks the user to confirm [sessionId]; [shown]: its prompt went on screen now. False:
     * not the attempt (any more), so nothing is to be shown for it.
     */
    @Synchronized
    fun asked(sessionId: Int, shown: Boolean, now: Long): Boolean {
        val a = attempt?.takeIf { it.sessionId == sessionId } ?: return false
        attempt = a.copy(asked = true, shown = shown, since = if (shown) now else a.since)
        return true
    }

    /**
     * The prompt of [sessionId] goes on screen (again): the wait starts anew. Null: not the
     * attempt, or Android has not asked.
     */
    @Synchronized
    fun shown(sessionId: Int, now: Long): Show? {
        val a = attempt?.takeIf { it.sessionId == sessionId && it.asked } ?: return null
        attempt = a.copy(shown = true, since = now)
        return if (a.shown) Show.AGAIN else Show.FIRST
    }

    /** How the prompt goes up. */
    enum class Show {
        /**
         * The session's prompt has not been on screen yet. A prompt of an earlier session may
         * still wait in the installer's task (left with Home, its session abandoned since): it is
         * to be replaced, not brought to the front.
         */
        FIRST,

        /** It was on screen: its task is brought to the front again. */
        AGAIN,
    }

    /** The app came on screen; [sessionAlive]: Android still has the attempt's session. */
    @Synchronized
    fun onOpen(sessionAlive: Boolean, now: Long): OnOpen {
        val a = attempt ?: return OnOpen.NONE
        return when {
            !sessionAlive -> {
                attempt = null
                OnOpen.GONE
            }
            now - a.since >= limitMs -> {
                giveUp()
                OnOpen.TIMED_OUT
            }
            a.asked && !a.shown -> OnOpen.SHOW_PROMPT
            else -> OnOpen.WAIT
        }
    }

    /** When the timer has to look next; null: nothing to wait for. */
    @Synchronized
    fun dueAt(): Long? = attempt?.let { it.since + limitMs }

    /** The timer: the session to abandon if the attempt ran past the limit, else null. */
    @Synchronized
    fun expire(now: Long): Int? {
        val a = attempt ?: return null
        return if (now - a.since >= limitMs) giveUp() else null
    }

    /** Stops following the attempt (to abandon its session); its id, or null if there was none. */
    @Synchronized
    fun giveUp(): Int? {
        val a = attempt ?: return null
        attempt = null
        remember(a.sessionId)
        return a.sessionId
    }

    /** A session of an earlier attempt, abandoned before a new one is created. */
    @Synchronized
    fun abandoning(sessionId: Int) {
        if (attempt?.sessionId == sessionId) giveUp() else remember(sessionId)
    }

    /** A final result for [sessionId] came (success, failure, cancelled). Ends the attempt if it is its. */
    @Synchronized
    fun ended(sessionId: Int): Whose = when {
        attempt?.sessionId == sessionId -> {
            attempt = null
            Whose.CURRENT
        }
        sessionId in abandoned -> Whose.ABANDONED
        else -> Whose.OTHER
    }

    private fun remember(sessionId: Int) {
        abandoned.remove(sessionId)
        abandoned.addLast(sessionId)
        while (abandoned.size > KEEP_ABANDONED) abandoned.removeFirst()
    }

    companion object {
        /** No result this long after the commit or the prompt going on screen: stop waiting. */
        const val LIMIT_MS = 10 * 60_000L
        private const val KEEP_ABANDONED = 64
    }
}
