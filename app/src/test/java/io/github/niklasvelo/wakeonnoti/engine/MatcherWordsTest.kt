package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.MatchField
import io.github.niklasvelo.wakeonnoti.data.MatchMode
import io.github.niklasvelo.wakeonnoti.data.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A rule's words: plain, whole words, patterns, and the words that cancel.
 *
 * These run on the JVM's regex engine, the phone has its own (ICU). The two differ in what \b, \w
 * and \d take outside ASCII, so no test here leans on that. Whole words do not either: they name
 * Unicode letters and digits.
 */
class MatcherWordsTest {
    private fun noti(text: String, title: String = "Anna", pkg: String = "org.example.chat") =
        NotiEvent(pkg = pkg, appName = "Chat", title = title, text = text)

    private fun fits(rule: Rule, text: String, title: String = "Anna") = Matcher.matches(rule, noti(text, title))

    private fun assertFits(rule: Rule, vararg texts: String) =
        texts.forEach { assertTrue("should fit: <$it>", fits(rule, it)) }

    private fun assertDoesNotFit(rule: Rule, vararg texts: String) =
        texts.forEach { assertFalse("should not fit: <$it>", fits(rule, it)) }

    private fun words(vararg words: String) = Rule(keywords = words.toList())
    private fun whole(vararg words: String) = Rule(keywords = words.toList(), wholeWord = true)
    private fun patterns(vararg patterns: String) = Rule(mode = MatchMode.REGEX, keywords = patterns.toList())

    // ------------------------------------------------------------ plain words --

    @Test
    fun `one of the words is enough, also inside a longer word`() {
        val rule = words("wake", "alarm")
        assertFits(rule, "wake", "I am awake", "fire alarm", "alarms everywhere")
        assertDoesNotFit(rule, "hello", "wak e", "")
    }

    @Test
    fun `all words must be there, in any order and spread over title and text`() {
        val rule = Rule(mode = MatchMode.ALL, keywords = listOf("anna", "wake", "now"))
        assertTrue(fits(rule, "now, please wake up"))
        assertFalse(fits(rule, "please wake up"))
        assertFalse(fits(rule, "now, please wake up", title = "Bob"))
    }

    @Test
    fun `a phrase must stand as written`() {
        assertFits(words("wake up"), "wake up", "Please wake up now")
        assertDoesNotFit(words("wake up"), "wake me up", "wake  up", "up wake")
    }

    @Test
    fun `without words every notification fits, in every mode`() {
        for (mode in MatchMode.entries) {
            assertTrue("$mode", fits(Rule(mode = mode), "anything"))
            assertTrue("$mode", fits(Rule(mode = mode), "", title = ""))
        }
    }

    @Test
    fun `case does not matter unless the rule says so, umlauts included`() {
        for (rule in listOf(words("ärger"), whole("ärger"), patterns("ärger"))) {
            assertTrue("$rule", fits(rule, "ÄRGER im Büro"))
            assertFalse("$rule", fits(rule.copy(caseSensitive = true), "ÄRGER im Büro"))
            assertTrue("$rule", fits(rule.copy(caseSensitive = true), "kein ärger"))
        }
    }

    // ------------------------------------------------------------------ fields --

    @Test
    fun `only the chosen field is searched`() {
        val inTitle = noti("hello", title = "wake up")
        val inText = noti("wake up", title = "hello")
        val rule = words("wake")
        assertTrue(Matcher.matches(rule.copy(field = MatchField.TITLE), inTitle))
        assertFalse(Matcher.matches(rule.copy(field = MatchField.TITLE), inText))
        assertFalse(Matcher.matches(rule.copy(field = MatchField.TEXT), inTitle))
        assertTrue(Matcher.matches(rule.copy(field = MatchField.TEXT), inText))
        assertTrue(Matcher.matches(rule.copy(field = MatchField.ANYWHERE), inTitle))
        assertTrue(Matcher.matches(rule.copy(field = MatchField.ANYWHERE), inText))
    }

    @Test
    fun `anywhere does not run the title's end into the text's start`() {
        for (rule in listOf(words("wake up"), words("wakeup"), whole("wake up"), patterns("wake.up"))) {
            assertFalse("$rule", fits(rule, "up", title = "wake"))
        }
    }

    // ------------------------------------------------------------- whole words --

    @Test
    fun `a whole word is not part of a longer one`() {
        assertDoesNotFit(whole("wake"), "awake", "wakes", "wake2", "2wake", "wake_up", "_wake", "awaken")
        assertFits(
            whole("wake"),
            "wake", "Wake!", "(wake)", "wake-up", "please, wake.", "\"wake\"", "line one\nwake\nline three", "⏰wake⏰",
        )
    }

    @Test
    fun `letters of every script count as part of a word`() {
        assertDoesNotFit(whole("tür"), "Türen", "Haustür", "Türöffner")
        assertFits(whole("tür"), "Die Tür ist offen", "Tür!")
        assertDoesNotFit(whole("кот"), "который", "скот")
        assertFits(whole("кот"), "мой кот спит")
    }

    @Test
    fun `a later whole occurrence counts, after one inside a longer word`() {
        assertFits(whole("wake"), "awake? then wake")
    }

    @Test
    fun `a whole phrase`() {
        assertFits(whole("wake up"), "please wake up!")
        assertDoesNotFit(whole("wake up"), "awake up", "wake upon")
    }

    @Test
    fun `signs in a word are meant as written, never as a pattern`() {
        for (rule in listOf(words("c++"), whole("c++"))) {
            assertFits(rule, "I like C++!")
            assertDoesNotFit(rule, "c+", "cc")
        }
        for (word in listOf("a.b", "(urgent)", "$5", "[x]", "\\E.*", "*", "?")) {
            assertTrue(word, fits(whole(word), "see $word here"))
            assertTrue(word, fits(words(word), "see $word here"))
        }
        assertDoesNotFit(whole("a.b"), "axb")
        assertDoesNotFit(whole("\\E.*"), "anything at all")
    }

    // ------------------------------------------------------- words that cancel --

    @Test
    fun `any one cancelling word is enough, and the log names it`() {
        val rule = words("wake").copy(excludes = listOf("test", "drill"))
        assertNull(Matcher.whyNot(rule, noti("wake up")))
        assertEquals("contains “drill”", Matcher.whyNot(rule, noti("wake up, only a DRILL")))
        assertEquals("contains “test”", Matcher.whyNot(rule, noti("wake up, test drill")))
    }

    @Test
    fun `cancelling words also stop a rule without words, in every mode`() {
        for (mode in MatchMode.entries) {
            assertFalse("$mode", fits(Rule(mode = mode, excludes = listOf("newsletter")), "Our newsletter"))
        }
    }

    @Test
    fun `cancelling words are searched in the chosen field only`() {
        val rule = Rule(field = MatchField.TITLE, excludes = listOf("test"))
        assertTrue(fits(rule, "a test", title = "Anna"))
        assertFalse(fits(rule, "hello", title = "a test"))
    }

    @Test
    fun `cancelling words follow whole words and case`() {
        val loose = Rule(excludes = listOf("test"))
        assertDoesNotFit(loose, "latest news", "a TEST")
        val strict = loose.copy(wholeWord = true, caseSensitive = true)
        assertFits(strict, "latest news", "a TEST")
        assertDoesNotFit(strict, "a test")
    }

    @Test
    fun `in pattern mode the cancelling words are still plain words`() {
        val rule = patterns("wake").copy(excludes = listOf("t.st"))
        assertFits(rule, "wake test")
        assertDoesNotFit(rule, "wake t.st")
    }

    // ---------------------------------------------------------------- patterns --

    @Test
    fun `a pattern may fit anywhere in the text`() {
        assertFits(patterns("wake\\s+up"), "please wake   up now", "wake\tup")
        assertDoesNotFit(patterns("wake\\s+up"), "wakeup")
        assertFits(patterns("code [0-9]{4}\\b"), "your code 1234.")
        assertDoesNotFit(patterns("code [0-9]{4}\\b"), "your code 123", "your code 12345")
    }

    @Test
    fun `one of several patterns is enough`() {
        val rule = patterns("fire|smoke", "^help")
        assertTrue(fits(rule, "smoke in the kitchen"))
        assertTrue(Matcher.matches(rule.copy(field = MatchField.TEXT), noti("help me")))
        assertFalse(fits(rule, "all quiet"))
    }

    @Test
    fun `a broken pattern is skipped and the others still count`() {
        assertNull(Matcher.pattern(Rule(), "(wake"))
        assertNotNull(Matcher.pattern(Rule(), "(wake)"))
        assertFits(patterns("(", "wake"), "wake up")
        assertDoesNotFit(patterns("(", "wake"), "(")
    }

    @Test
    fun `a rule with only broken patterns never fires, and says so as for missing words`() {
        val rule = patterns("(", "[a-")
        assertDoesNotFit(rule, "(", "[a-", "anything")
        assertEquals("its words are not in it", Matcher.whyNot(rule, noti("anything")))
    }

    @Test
    fun `the whole word option does not change a pattern`() {
        assertFits(patterns("wake").copy(wholeWord = true), "I am awake")
    }

    @Test
    fun `anchors are those of the searched field`() {
        val text = patterns("^wake", "now$").copy(field = MatchField.TEXT)
        assertFits(text, "wake up", "do it now")
        assertDoesNotFit(text, "please wake up", "now or never")

        // anywhere searches title, line break, text as one: ^ is the title's start, $ the text's end
        assertFalse(fits(patterns("^wake"), "wake up", title = "Anna"))
        assertTrue(fits(patterns("^Anna"), "wake up", title = "Anna"))
        assertTrue(fits(patterns("up$"), "wake up", title = "Anna"))
        assertFalse(fits(patterns("Anna$"), "wake up", title = "Anna"))
        // unless the pattern asks for lines itself
        assertTrue(fits(patterns("(?m)^wake"), "wake up", title = "Anna"))
        assertTrue(fits(patterns("(?m)Anna$"), "wake up", title = "Anna"))
    }

    @Test
    fun `the editor says what the anchors mean, where title and text are one and nowhere else`() {
        for (mode in MatchMode.entries) {
            for (field in MatchField.entries) {
                val note = Matcher.anchorNote(Rule(mode = mode, field = field))
                assertEquals("$mode $field", mode == MatchMode.REGEX && field == MatchField.ANYWHERE, note != null)
            }
        }
        // what it says is what the test above holds the matcher to
        val note = Matcher.anchorNote(Rule(mode = MatchMode.REGEX))!!
        for (said in listOf("^ is the start of the title", "$ the end of the text", "(?m)")) {
            assertTrue(said, note.contains(said))
        }
    }

    @Test
    fun `next to patterns whole words holds for the cancelling words, and the editor says so`() {
        val loose = patterns("wake").copy(excludes = listOf("test"))
        assertDoesNotFit(loose, "wake, the latest")
        val strict = loose.copy(wholeWord = true)
        assertFits(strict, "wake, the latest", "awake, the latest")  // the pattern itself stays loose
        assertDoesNotFit(strict, "wake, a test")

        assertTrue(Matcher.wholeWordLabel(MatchMode.REGEX).startsWith("Whole words only for “But not”"))
        for (mode in listOf(MatchMode.ANY, MatchMode.ALL)) {
            assertTrue("$mode", Matcher.wholeWordLabel(mode).startsWith("Whole words only ("))
        }
    }

    // --------------------------------------------------------- order of checks --

    @Test
    fun `the log says the app first, then the cancelling word, then the missing words`() {
        val rule = words("wake").copy(apps = listOf("org.example.chat"), excludes = listOf("test"))
        assertEquals("another app", Matcher.whyNot(rule, noti("test", pkg = "org.example.mail")))
        assertEquals("contains “test”", Matcher.whyNot(rule, noti("test")))
        assertEquals("its words are not in it", Matcher.whyNot(rule, noti("hello")))
    }
}
