package io.github.niklasvelo.wakeonnoti.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The watchdog job and the boot receiver tell Android they are done only once the doctor's check
 * is over, or the limit ran out - exactly once, and never after Android stopped the job
 * (AutoAI task #1407).
 */
class CheckHoldTest {
    private val finished = AtomicInteger()
    private val errors: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun hold(limitMs: Long = 5_000, finish: () -> Unit = { finished.incrementAndGet() }) =
        CheckHold(limitMs, { what, e -> errors += "$what: ${e.message}" }, finish)

    /** Like the doctor: calls back from its own thread, [afterMs] later. */
    private fun doctor(afterMs: Long, log: MutableList<String>? = null): (() -> Unit) -> Unit = { done ->
        Thread {
            Thread.sleep(afterMs)
            log?.add("check over")
            done()
        }.start()
    }

    private fun timed(block: () -> CheckHold.Outcome): Pair<CheckHold.Outcome, Long> {
        val start = System.nanoTime()
        val outcome = block()
        return outcome to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
    }

    @Test
    fun finishesOnlyOnceTheCheckIsOver() {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val h = hold { log += "finished"; finished.incrementAndGet() }
        val (outcome, ms) = timed { h.run(check = doctor(afterMs = 300, log)) }
        assertEquals(CheckHold.Outcome.DONE, outcome)
        assertEquals(listOf("check over", "finished"), log.toList())
        assertEquals(1, finished.get())
        assertTrue("returned after ${ms} ms, before the check was over", ms >= 290)
    }

    @Test
    fun aCheckThatCallsBackAtOnceFinishesAtOnce() {
        val (outcome, ms) = timed { hold().run(check = { done -> done() }) }
        assertEquals(CheckHold.Outcome.DONE, outcome)
        assertEquals(1, finished.get())
        assertTrue("took ${ms} ms", ms < 1_000)
    }

    @Test
    fun aCheckThatNeverCallsBackIsCutOffAtTheLimit() {
        val (outcome, ms) = timed { hold(limitMs = 300).run(check = { }) }
        assertEquals(CheckHold.Outcome.TIMED_OUT, outcome)
        assertEquals(1, finished.get())
        assertTrue("cut off after ${ms} ms, before the limit", ms >= 290)
        assertTrue("cut off only after ${ms} ms", ms < 3_000)
    }

    @Test
    fun aCallBackAfterTheLimitDoesNotFinishAgain() {
        val late = AtomicReference<() -> Unit>()
        val outcome = hold(limitMs = 100).run(check = { done -> late.set(done) })
        assertEquals(CheckHold.Outcome.TIMED_OUT, outcome)
        late.get()()
        late.get()()
        assertEquals(1, finished.get())
    }

    @Test
    fun aCheckThatThrowsStillFinishesAndSaysWhy() {
        val (outcome, ms) = timed { hold().run(check = { throw IllegalStateException("no doctor") }) }
        assertEquals(CheckHold.Outcome.DONE, outcome)  // it is over: nothing will call back
        assertEquals(1, finished.get())
        assertEquals(listOf("check: no doctor"), errors.toList())
        assertTrue("waited ${ms} ms for a check that had failed", ms < 1_000)
    }

    @Test
    fun theUpdateCheckRunsMeanwhileAndTheCheckIsStillAwaited() {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val outcome = hold { log += "finished"; finished.incrementAndGet() }.run(
            check = doctor(afterMs = 400, log),
            alongside = { log += "update check" },
        )
        assertEquals(CheckHold.Outcome.DONE, outcome)
        assertEquals(listOf("update check", "check over", "finished"), log.toList())
    }

    @Test
    fun anUpdateCheckThatThrowsDoesNotEndTheWait() {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val outcome = hold { log += "finished"; finished.incrementAndGet() }.run(
            check = doctor(afterMs = 300, log),
            alongside = { throw RuntimeException("offline") },
        )
        assertEquals(CheckHold.Outcome.DONE, outcome)
        assertEquals(listOf("check over", "finished"), log.toList())
        assertEquals(listOf("alongside: offline"), errors.toList())
    }

    @Test
    fun aSlowUpdateCheckCountsTowardsTheLimitButIsNotCutShort() {
        val updateDone = CountDownLatch(1)
        val (outcome, ms) = timed {
            hold(limitMs = 200).run(
                check = { },  // never calls back
                alongside = { Thread.sleep(400); updateDone.countDown() },
            )
        }
        assertEquals(CheckHold.Outcome.TIMED_OUT, outcome)
        assertEquals(0, updateDone.count)
        // the limit had run out during the update check: no second wait after it
        assertTrue("took ${ms} ms", ms in 390..1_500)
    }

    @Test
    fun stoppedByAndroidItReturnsAtOnceAndNeverFinishes() {
        val h = hold(limitMs = 10_000)
        val late = AtomicReference<() -> Unit>()
        Thread { Thread.sleep(200); h.stop() }.start()
        val (outcome, ms) = timed { h.run(check = { done -> late.set(done) }) }
        assertEquals(CheckHold.Outcome.STOPPED, outcome)
        assertTrue("still waited ${ms} ms after the stop", ms < 3_000)
        late.get()()
        assertEquals(0, finished.get())
    }

    @Test
    fun stoppedBeforeTheCheckWasOverAlsoWhenItCallsBackAtOnce() {
        val h = hold()
        val outcome = h.run(check = { done -> h.stop(); done() })
        assertEquals(CheckHold.Outcome.STOPPED, outcome)
        assertEquals(0, finished.get())
    }

    @Test
    fun aFinishThatThrowsIsReportedNotThrown() {
        val outcome = hold(finish = { throw IllegalStateException("Broadcast already finished") })
            .run(check = { done -> done() })
        assertEquals(CheckHold.Outcome.DONE, outcome)
        assertEquals(listOf("finish: Broadcast already finished"), errors.toList())
    }

    @Test
    fun anInterruptedWaitStillFinishes() {
        val h = hold(limitMs = 10_000)
        val result = AtomicReference<CheckHold.Outcome>()
        val runner = Thread { result.set(h.run(check = { })) }
        runner.start()
        Thread.sleep(100)
        runner.interrupt()
        runner.join(3_000)
        assertFalse("still waiting after the interrupt", runner.isAlive)
        assertEquals(CheckHold.Outcome.TIMED_OUT, result.get())
        assertEquals(1, finished.get())
    }
}
