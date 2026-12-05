package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.MatchField
import io.github.niklasvelo.wakeonnoti.data.MatchMode
import io.github.niklasvelo.wakeonnoti.data.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * No pattern may hang the listener (AutoAI task #1421): given up after a while, counted as no match,
 * and said in the log.
 *
 * The JVM's regex engine shortcuts some patterns that run away on the phone's (ICU): "(a+)+$" only
 * grows with the square of the length here. "(.*a){30}$" does not end on either. The tests that use
 * it leave its thread running until the test JVM ends, as the app does until its process ends; each
 * such pattern stands in one test only, as [Matcher] keeps count of them.
 */
class PatternGuardTest {
    private val gaveUp = CopyOnWriteArrayList<String>()

    private fun noti(text: String, title: String = "Anna") =
        NotiEvent(pkg = "org.example.chat", appName = "Chat", title = title, text = text)

    private fun patterns(vararg patterns: String) =
        Rule(mode = MatchMode.REGEX, field = MatchField.TEXT, keywords = patterns.toList())

    private fun PatternGuard.found(pattern: String, text: String) = found(Regex(pattern), text) { gaveUp += it }

    private fun fits(rule: Rule, text: String) = Matcher.whyNot(rule, noti(text)) { p, why -> gaveUp += "$p: $why" } == null

    private fun millis(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000
    }

    // --------------------------------------------------------------- runaways --

    @Test
    fun `nested repeats against a long run of a and a b end quickly as no match`() {
        val text = "a".repeat(PatternGuard.MAX_CHARS - 1) + "b"
        val took = millis { assertFalse(fits(patterns("(a+)+$"), text)) }
        assertTrue("took $took ms", took < 10_000)

        // with a short limit, so that it is given up however fast this machine is
        val guard = PatternGuard(timeLimitMs = 20)
        assertFalse(guard.found("(a+)+$", text))
        assertTrue(gaveUp.last(), gaveUp.last().startsWith("It was not done after 20 ms."))
    }

    @Test
    fun `a pattern that never ends is given up at the time limit, and the verdict's log hears which and why`() {
        val rule = patterns("(.*a){30}$")
        var verdict: String? = null
        val took = millis {
            verdict = RuleVerdict.whyNot(rule, noti("a".repeat(40) + "b"), CallTracker(), { p, why -> gaveUp += "$p: $why" }) { null }
        }
        assertEquals("its words are not in it", verdict)
        assertTrue("took $took ms", took >= PatternGuard.TIME_LIMIT_MS - 100 && took < 10_000)
        assertEquals(1, gaveUp.size)
        assertTrue(gaveUp[0], gaveUp[0].startsWith("(.*a){30}$: It was not done after 1000 ms."))
    }

    @Test
    fun `a pattern that never ends does not take the rule's other patterns with it`() {
        assertTrue(fits(patterns("(.*a){31}$", "b$"), "a".repeat(40) + "b"))
        assertEquals(1, gaveUp.size)
    }

    @Test
    fun `with two runs still going a pattern is skipped, said once, until one of them is over`() {
        val release = CountDownLatch(1)
        val hanging = CopyOnWriteArrayList<Thread>()
        val searched = CopyOnWriteArrayList<String>()
        val guard = PatternGuard(timeLimitMs = 500, search = { _, text ->
            searched += text
            if (text == "hang") {
                hanging += Thread.currentThread()
                release.await()
            }
            true
        })
        try {
            assertFalse(guard.found("p", "hang"))
            // one still runs: the next text is looked at all the same
            assertTrue(guard.found("p", "fine"))
            assertFalse(guard.found("p", "hang"))
            assertEquals(2, gaveUp.size)

            val took = millis { repeat(20) { assertFalse(guard.found("p", "skipped")) } }
            assertTrue("a skipped pattern is not waited for, took $took ms", took < 2_000)
            assertFalse("skipped" in searched)
            assertEquals(3, gaveUp.size)
            assertTrue(gaveUp[2], gaveUp[2].startsWith("It is still running"))

            // another pattern, or the same one with other options, is not held up
            assertTrue(guard.found("q", "fine"))
            assertTrue(guard.found(Regex("p", RegexOption.IGNORE_CASE), "fine") { gaveUp += it })
        } finally {
            release.countDown()
        }
        assertEquals(2, hanging.size)
        hanging.forEach { it.join(5_000) }
        assertTrue(guard.found("p", "fine"))
        assertEquals(3, gaveUp.size)
    }

    @Test
    fun `a pattern that fails counts as no match, and the log hears why`() {
        val guard = PatternGuard(search = { _, _ -> throw StackOverflowError() })
        assertFalse(guard.found("p", "text"))
        assertEquals(listOf("It failed: StackOverflowError."), gaveUp.toList())
    }

    // ----------------------------------------------------------------- length --

    @Test
    fun `a pattern sees the first MAX_CHARS characters only, plain words see all`() {
        val last = "x".repeat(PatternGuard.MAX_CHARS - 4) + "wake"
        val beyond = "x".repeat(PatternGuard.MAX_CHARS) + "wake"
        assertTrue(fits(patterns("wake"), last))
        assertFalse(fits(patterns("wake"), beyond))
        assertTrue(fits(Rule(keywords = listOf("wake")), beyond))
        assertFalse(fits(Rule(excludes = listOf("wake")), beyond))
        assertTrue(gaveUp.isEmpty())
    }

    // ------------------------------------------------------- ordinary patterns --

    @Test
    fun `ordinary patterns find what they found without the guard`() {
        val guard = PatternGuard()
        val texts = listOf(
            "", "wake up", "please wake   up now", "WAKE UP", "your code 1234.", "line one\nwake\nline three",
            "smoke in the kitchen", "help me", "ÄRGER im Büro", "x".repeat(3000) + " fire " + "y".repeat(3000),
        )
        val patterns = listOf(
            "wake", "^wake", "up$", "wake\\s+up", "code [0-9]{4}\\b", "(?m)^wake$", "fire|smoke", "^help",
            "ärger", "(a+)+$", ".*fire.*", "",
        )
        for (pattern in patterns) for (options in listOf(emptySet(), setOf(RegexOption.IGNORE_CASE))) {
            val regex = Regex(pattern, options)
            for (text in texts) {
                val what = "<$pattern> $options in <${text.take(40)}>"
                assertEquals(what, regex.containsMatchIn(text), guard.found(regex, text) { gaveUp += it })
            }
        }
        assertTrue(gaveUp.toString(), gaveUp.isEmpty())
    }
}
