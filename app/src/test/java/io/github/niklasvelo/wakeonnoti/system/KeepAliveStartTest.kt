package io.github.niklasvelo.wakeonnoti.system

import io.github.niklasvelo.wakeonnoti.system.KeepAliveStart.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keep-alive service's start (AutoAI task #1422): a refused or ignored one is kept with its
 * reason, goes to the log once and shows in the status list, which goes by what really runs.
 */
class KeepAliveStartTest {
    /** Like Android's own (12+): ForegroundServiceStartNotAllowedException is an IllegalStateException. */
    private class ForegroundServiceStartNotAllowedException(msg: String) : IllegalStateException(msg)

    private val notAllowed = ForegroundServiceStartNotAllowedException(
        "startForegroundService() not allowed due to mAllowStartForeground false: service app/.KeepAliveService",
    )

    private var clock = 1_000L
    /** What Android says about the service; null: it cannot be asked. */
    private var foreground: Boolean? = false
    private val reported = mutableListOf<String>()
    private val causes = mutableListOf<Exception?>()

    private val starts = KeepAliveStart({ clock }, object : KeepAliveStart.Report {
        override fun refused(refusal: KeepAliveStart.Refusal, cause: Exception?, news: Boolean) {
            reported += (if (news) "new " else "again ") + refusal.kind
            causes += cause
        }

        override fun recovered() {
            reported += "recovered"
        }
    })

    private val state get() = starts.state.value

    private fun request(refuse: Exception? = null) =
        starts.request({ foreground }) { refuse?.let { throw it } }

    /** onStartCommand: [after] is what Android says once startForeground returned. */
    private fun promote(refuse: Exception? = null, after: Boolean? = true) =
        starts.promote({ foreground }) {
            refuse?.let { throw it }
            foreground = after
        }

    private fun row(enabled: Boolean = true) = KeepAliveStart.row(enabled, state, foreground) { "at $it" }

    @Test
    fun `a start that works is first starting, then running, and nothing is reported`() {
        assertTrue(request())
        assertEquals(State.Starting, state)
        assertEquals(KeepAliveStart.Row(true, "Keep-alive service starting…", ""), row())

        assertTrue(promote())
        assertEquals(State.Running, state)
        assertEquals(KeepAliveStart.Row(true, "Keep-alive service running", ""), row())
        assertEquals(emptyList<String>(), reported)
    }

    @Test
    fun `a refused startForegroundService is kept with its reason and shown`() {
        clock = 42
        assertFalse(request(notAllowed))

        val refused = state as State.Refused
        assertEquals(42, refused.at)
        assertEquals("ForegroundServiceStartNotAllowedException", refused.refusal.kind)
        assertEquals("ForegroundServiceStartNotAllowedException: ${notAllowed.message}", refused.refusal.what)
        assertEquals(listOf("new ForegroundServiceStartNotAllowedException"), reported)
        assertEquals(listOf<Exception?>(notAllowed), causes)

        val row = row()!!
        assertFalse(row.ok)
        assertEquals("Keep-alive service not running", row.title)
        assertTrue(row.detail, row.detail.startsWith(
            "Android did not start it (at 42): ForegroundServiceStartNotAllowedException: startForegroundService() not allowed",
        ))
        assertTrue(row.detail, row.detail.contains("Tap Start"))
    }

    @Test
    fun `a refused startForeground ends the service and is kept too`() {
        request()
        val refusal = SecurityException("Foreground not allowed as per app op")

        assertFalse("nothing runs: the service has to end", promote(refusal))

        assertEquals("SecurityException: Foreground not allowed as per app op", (state as State.Refused).refusal.what)
        assertEquals(listOf("new SecurityException"), reported)
        // the onDestroy that follows the service's own stop keeps the reason
        starts.destroyed()
        assertTrue(state is State.Refused)
        assertFalse(row()!!.ok)
    }

    @Test
    fun `a restart by the system, with no request before it, is caught too`() {
        assertFalse(promote(notAllowed))
        assertEquals(listOf("new ForegroundServiceStartNotAllowedException"), reported)
    }

    @Test
    fun `the log gets one entry however often the same refusal comes, with the time of the newest`() {
        request(notAllowed)
        clock = 2_000
        request(notAllowed)
        // another try that Android takes does not make it news again, only running does
        request()
        promote(notAllowed)

        assertEquals(
            listOf("new", "again", "again").map { "$it ForegroundServiceStartNotAllowedException" },
            reported,
        )
        assertEquals(2_000, (state as State.Refused).at)
    }

    @Test
    fun `another kind of refusal is news, but kinds taking turns do not fill the log`() {
        // as with restricted battery use: startForegroundService throws, startForeground is ignored
        repeat(3) {
            request(notAllowed)
            promote(after = false)
        }
        assertEquals(
            listOf("new ForegroundServiceStartNotAllowedException", "new ignored") +
                List(2) { listOf("again ForegroundServiceStartNotAllowedException", "again ignored") }.flatten(),
            reported,
        )
        assertEquals(KeepAliveStart.IGNORED, (state as State.Refused).refusal)
    }

    @Test
    fun `running after a refusal says so once, and the next refusal is news again`() {
        request(notAllowed)
        request()
        promote()
        promote()
        assertEquals(State.Running, state)
        assertTrue(row()!!.ok)

        foreground = false
        request(notAllowed)
        assertEquals(
            listOf("new ForegroundServiceStartNotAllowedException", "recovered", "new ForegroundServiceStartNotAllowedException"),
            reported,
        )
    }

    @Test
    fun `switching it off forgets the refusal, and no line shows`() {
        request(notAllowed)
        starts.switchedOff()
        assertEquals(State.Off, state)
        assertNull(row(enabled = false))

        request(notAllowed)
        assertEquals("new ForegroundServiceStartNotAllowedException", reported.last())
    }

    @Test
    fun `asking again while it runs neither goes back to starting nor needs a second look`() {
        request()
        promote()
        assertFalse(request())
        assertEquals(State.Running, state)
    }

    @Test
    fun `a repeated start refused while it runs leaves it running`() {
        request()
        promote()

        assertFalse(request(notAllowed))
        assertEquals(State.Running, state)
        assertTrue("it goes on", promote(notAllowed))
        assertEquals(State.Running, state)
        assertTrue(row()!!.ok)
        // for logcat only
        assertEquals(listOf("again", "again").map { "$it ForegroundServiceStartNotAllowedException" }, reported)
    }

    @Test
    fun `a sticky restart that stays in the foreground though both calls are refused takes the log entry back`() {
        // seen on Android 15: at the app's start the service was not listed as running yet, a moment later it was
        request(notAllowed)
        foreground = true

        assertTrue(promote(SecurityException("Foreground not allowed as per app op")))

        assertEquals(State.Running, state)
        assertEquals(
            listOf("new ForegroundServiceStartNotAllowedException", "again SecurityException", "recovered"),
            reported,
        )
    }

    @Test
    fun `a startForeground that Android silently ignores is a failed start, and the service is left be`() {
        request()

        assertTrue(promote(after = false))

        assertEquals(KeepAliveStart.IGNORED, (state as State.Refused).refusal)
        assertEquals(listOf("new ignored"), reported)
        assertEquals(listOf<Exception?>(null), causes)
        assertTrue(row()!!.detail, row()!!.detail.contains("Android ignored the request"))
    }

    @Test
    fun `a start that never comes is a failed one after the time limit`() {
        request()
        starts.overdue { foreground }

        assertEquals(KeepAliveStart.NOT_STARTED, (state as State.Refused).refusal)
        assertEquals(listOf("new not started"), reported)
        assertFalse(row()!!.ok)

        // should it come after all, it counts
        promote()
        assertEquals(State.Running, state)
        assertEquals("recovered", reported.last())
    }

    @Test
    fun `the look after the time limit changes nothing once the start has its answer`() {
        request()
        promote()
        starts.overdue { foreground }
        assertEquals(State.Running, state)

        starts.switchedOff()
        foreground = false
        starts.overdue { foreground }
        assertEquals(State.Off, state)

        request(notAllowed)
        starts.overdue { false }
        assertEquals("ForegroundServiceStartNotAllowedException", (state as State.Refused).refusal.kind)
        assertEquals(1, reported.size)
    }

    @Test
    fun `a service that ends although switched on shows as not running`() {
        request()
        promote()
        starts.destroyed()
        foreground = false

        assertEquals(State.Ended, state)
        val row = row()!!
        assertFalse(row.ok)
        assertTrue(row.detail, row.detail.startsWith("Switched on, but it is not running."))
    }

    @Test
    fun `the old instance ending does not end a start that is pending`() {
        // switched off and straight on again: stop, start, then the old one's onDestroy
        starts.switchedOff()
        request()
        starts.destroyed()
        assertEquals(State.Starting, state)
    }

    @Test
    fun `the status list goes by what Android says runs, not by what was remembered`() {
        request()
        promote()
        // taken out of the foreground since
        foreground = false
        assertFalse(row()!!.ok)

        request(notAllowed)
        foreground = true
        assertEquals("Keep-alive service running", row()!!.title)
    }

    @Test
    fun `where Android cannot be asked, the service's own start counts`() {
        foreground = null
        assertTrue(request())
        assertTrue(promote(after = null))
        assertEquals(State.Running, state)
        assertEquals("Keep-alive service running", row()!!.title)
        assertFalse(request(notAllowed))
        assertEquals(State.Running, state)

        starts.destroyed()
        assertFalse(row()!!.ok)
        assertFalse(request(notAllowed))
        assertTrue(state is State.Refused)
    }

    @Test
    fun `switched on and never asked for shows as not running`() {
        assertEquals(State.Off, state)
        assertFalse(row()!!.ok)
    }

    @Test
    fun `the Intent Android writes into its message does not push the reason off the line`() {
        // as thrown by startForegroundService on Android 15 with the app op denied
        val refused = SecurityException(
            "Unable to start service Intent { cmp=io.github.niklasvelo.wakeonnoti.debug/" +
                "io.github.niklasvelo.wakeonnoti.system.KeepAliveService }: foreground not allowed as per app op",
        )
        assertEquals(
            "SecurityException: Unable to start service: foreground not allowed as per app op",
            KeepAliveStart.refusal(refused).what,
        )
    }

    @Test
    fun `a reason is one line, short in the list and longer in the log`() {
        assertEquals("SecurityException", KeepAliveStart.refusal(SecurityException()).what)
        assertEquals("SecurityException: a b c", KeepAliveStart.refusal(SecurityException(" a\nb\r\n\tc ")).what)

        val long = KeepAliveStart.refusal(SecurityException("x".repeat(5000)))
        assertEquals("SecurityException: " + "x".repeat(300) + "…", long.what)
        assertTrue(KeepAliveStart.logText(long).startsWith(long.what + "\n"))
        assertTrue(KeepAliveStart.logText(long).contains("tap Start in the status list"))

        request(SecurityException("x".repeat(5000)))
        val line = row()!!.detail.lines().first()
        assertTrue(line, line.endsWith("x…"))
        assertEquals("Android did not start it (at 1000): ".length + 160 + 1, line.length)
    }
}
