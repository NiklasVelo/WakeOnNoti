package io.github.niklasvelo.wakeonnoti.system

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds a job or a broadcast until the listener check it started is over (AutoAI task #1407).
 *
 * Android may freeze or kill the process as soon as its job or broadcast is reported done. A
 * process whose listener is gone has nothing else that keeps it, and that is just when the doctor
 * repairs (ListenerDoctor, up to ~20 s). Reported done right away, as up to 0.4.1, the repair
 * stopped halfway until the next job (15 min) or boot. So [run] calls [finish] only once the check,
 * and the repair it may start, called back - or once [limitMs] ran out, so that Android hears in
 * time even from a check that hangs: a broadcast held too long is an ANR, a job too long is stopped.
 *
 * [finish] runs once at most, never after [stop], and also when the check or [finish] throw.
 * One instance per job or broadcast. No Android in it: unit-tested.
 */
internal class CheckHold(
    private val limitMs: Long,
    /** What went wrong, for the log: "check", "alongside" or "finish", and the exception. */
    private val onError: (what: String, e: Throwable) -> Unit = { _, _ -> },
    private val finish: () -> Unit,
) {
    enum class Outcome {
        /** The check called back in time. */
        DONE,
        /** [limitMs] ran out first; the check may still be running. */
        TIMED_OUT,
        /** Android ended the job itself ([stop]); [finish] was not called. */
        STOPPED,
    }

    private val over = CountDownLatch(1)
    private val finished = AtomicBoolean(false)

    @Volatile
    private var stopped = false

    /**
     * Blocks, so it needs a thread of its own. [check] starts the check and calls the callback it
     * is given once that is over, from any thread. [alongside] runs meanwhile on this thread (the
     * job's update check); its time counts towards [limitMs], but it is never cut short.
     */
    fun run(check: (done: () -> Unit) -> Unit, alongside: () -> Unit = {}): Outcome {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMs)
        try {
            try {
                check { over.countDown() }
            } catch (e: Exception) {
                onError("check", e)
                over.countDown()  // it will not call back now
            }
            try {
                alongside()
            } catch (e: Exception) {
                onError("alongside", e)
            }
            val inTime = try {
                over.await(maxOf(0L, end - System.nanoTime()), TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            return when {
                stopped -> Outcome.STOPPED
                inTime -> Outcome.DONE
                else -> Outcome.TIMED_OUT
            }
        } finally {
            // Android already ended a stopped job and wants no answer any more
            if (!stopped && finished.compareAndSet(false, true)) {
                try {
                    finish()
                } catch (e: Exception) {
                    onError("finish", e)
                }
            }
        }
    }

    /** Android ended the job itself (JobService.onStopJob): stop waiting, and do not [finish]. */
    fun stop() {
        stopped = true
        over.countDown()
    }
}
