package io.github.niklasvelo.wakeonnoti.engine

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Looks for a rule's pattern so that no pattern can hang the listener (AutoAI task #1421).
 *
 * The rules are checked on the main thread, and a pattern with repeats inside repeats, like
 * "(a+)+$", can take practically forever on a text that nearly fits. So a pattern sees the first
 * [maxChars] characters only, and runs on a thread of its own that is waited for [timeLimitMs] at
 * most. Given up counts as no match.
 *
 * Not a CharSequence that throws after a deadline: Android's Matcher copies the input (toString(),
 * then into ICU's own memory) and never calls charAt() while it matches (read in AOSP 15). That
 * would work on the JVM of the tests and do nothing on a phone.
 *
 * Nothing can end a match that is running there: a given-up thread goes on, at the lowest priority,
 * until its match or the process ends. A pattern with [maxStuck] of those is therefore not started
 * again before one of them is over, so they do not pile up with every notification. Two, not one:
 * after one text that sets a pattern off, the next one is still looked at.
 *
 * No Android in here, so tests reach it.
 */
class PatternGuard(
    private val timeLimitMs: Long = TIME_LIMIT_MS,
    private val maxChars: Int = MAX_CHARS,
    private val maxStuck: Int = MAX_STUCK,
    private val search: (Regex, String) -> Boolean = { regex, text -> regex.containsMatchIn(text) },
) {
    private data class Id(val pattern: String, val options: Set<RegexOption>)

    /** A pattern's given-up threads, as far as they may still run. */
    private val stuck = HashMap<Id, MutableList<Thread>>()

    /** Skipped patterns [found] has said so of already. */
    private val skipSaid = HashSet<Id>()

    /**
     * Whether [regex] is found in [text]. False also when it was given up; [gaveUp] then hears why,
     * for the log. Of a pattern that is skipped it hears the first time only, or every notification
     * would add the same entry.
     */
    @Synchronized
    fun found(regex: Regex, text: String, gaveUp: (why: String) -> Unit): Boolean {
        val id = Id(regex.pattern, regex.options)
        val running = stuck.getOrPut(id) { mutableListOf() }
        running.removeAll { !it.isAlive }
        if (running.size >= maxStuck) {
            if (skipSaid.add(id)) {
                gaveUp(
                    "It is still running on earlier notifications and is not started again before one of " +
                        "those runs ends. Until then it counts as no match, without another entry here.",
                )
            }
            return false
        }
        skipSaid.remove(id)

        val seen = if (text.length > maxChars) text.substring(0, maxChars) else text
        val task = FutureTask { search(regex, seen) }
        val runner = thread(isDaemon = true, name = "rule-pattern") { task.run() }
        return try {
            task.get(timeLimitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            runner.priority = Thread.MIN_PRIORITY
            running += runner
            gaveUp(
                "It was not done after $timeLimitMs ms. Repeats inside repeats, like (a+)+, can take " +
                    "practically forever: write the pattern another way.",
            )
            false
        } catch (e: ExecutionException) {
            // a StackOverflowError, for one: only this pattern is lost, not the other rules
            gaveUp("It failed: ${e.cause?.javaClass?.simpleName}.")
            false
        }
    }

    companion object {
        /**
         * What a pattern sees of the searched text. Well above what one notification text usually
         * holds; plain words are not cut, they cannot run away.
         */
        const val MAX_CHARS = 8000

        /** Generous: an ordinary pattern needs milliseconds, and giving one up means no alarm. */
        const val TIME_LIMIT_MS = 1000L

        const val MAX_STUCK = 2
    }
}
