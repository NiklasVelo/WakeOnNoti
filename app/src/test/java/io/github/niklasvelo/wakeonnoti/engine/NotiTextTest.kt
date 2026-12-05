package io.github.niklasvelo.wakeonnoti.engine

import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a notification's title and text are put together from what its extras hold, which is what the
 * keywords are searched in and what {title} and {text} send.
 */
class NotiTextTest {
    private fun title(conversation: String = "", title: String = "", bigTitle: String = "", sender: String? = null) =
        NotiEvent.titleOf(conversation, title, bigTitle, sender)

    /** [extras]: text, big text, sub text, summary, info, as NotiEvent.from reads them; "" where absent. */
    private fun text(
        message: CharSequence? = null,
        text: String = "",
        bigText: String = "",
        subText: String = "",
        summary: String = "",
        info: String = "",
        lines: Array<CharSequence?>? = null,
        ticker: CharSequence? = null,
    ) = NotiEvent.textOf(message, listOf(text, bigText, subText, summary, info), lines, ticker)

    // ----------------------------------------------------------------- title --

    @Test
    fun `the chat's name, the title and the sender are joined, each once`() {
        assertEquals("Family · Anna", title(conversation = "Family", title = "Family", sender = "Anna"))
        assertEquals("Anna", title(title = "Anna", sender = "Anna"))
        assertEquals("Family · Mail · Anna", title(conversation = "Family", title = "Mail", sender = "Anna"))
    }

    @Test
    fun `a part that stands in a longer one as whole words is left out`() {
        assertEquals("Anna Beispiel", title(title = "Anna", bigTitle = "Anna Beispiel", sender = "Anna"))
        assertEquals(
            "Family (2 messages): Anna",
            title(conversation = "Family", title = "Family (2 messages): Anna", sender = "Anna"),
        )
        // a later whole occurrence counts, after one inside a longer word
        assertEquals("Annabell and Anna", title(title = "Annabell and Anna", sender = "Anna"))
        // signs in a part are meant as written, never as a pattern
        assertEquals("Team (A+) news", title(title = "Team (A+) news", sender = "(A+)"))
        // case is part of the letters
        assertEquals("ANNA · anna", title(title = "ANNA", bigTitle = "anna"))
    }

    @Test
    fun `letters inside a longer word are no repeat`() {
        assertEquals("Annabell's party · Anna", title(conversation = "Annabell's party", sender = "Anna"))
        assertEquals("Joanna's group · anna", title(conversation = "Joanna's group", sender = "anna"))
        assertEquals("Anna2 · Anna", title(title = "Anna2", sender = "Anna"))
        assertEquals("anna_b · anna", title(title = "anna_b", sender = "anna"))
        assertEquals("Jürgen · Jür", title(title = "Jürgen", sender = "Jür"))
        // a script that writes vowels as marks: the mark belongs to the word
        assertEquals("रामा · राम", title(title = "रामा", sender = "राम"))
        // the text is put together the same way: a short message is not swallowed by an account's name
        assertEquals("ok\nBookshop", text(message = "ok", subText = "Bookshop"))
    }

    @Test
    fun `a contact's rule finds the sender in a group whose name starts with the same letters`() {
        val e = NotiEvent(pkg = "org.example.chat", appName = "Chat", text = "hi", title = title("Annabell's party", sender = "Anna"))
        assertTrue(Matcher.matches(Rule(contacts = listOf(RuleContact(name = "Anna"))), e))
    }

    @Test
    fun `no part at all makes an empty title`() {
        assertEquals("", title())
        assertEquals("", title(sender = ""))
    }

    // ------------------------------------------------------------------ text --

    @Test
    fun `the parts stand one per line, in a fixed order`() {
        assertEquals(
            "message\ntext\nbig\nsub\nsummary\ninfo\nlast line",
            text(
                message = "message", text = "text", bigText = "big", subText = "sub", summary = "summary", info = "info",
                lines = arrayOf("last line"),
            ),
        )
    }

    @Test
    fun `a big text that repeats the text appears once`() {
        assertEquals("Hello there, how are you?", text(text = "Hello there", bigText = "Hello there, how are you?"))
        assertEquals("Hello", text(message = "Hello", text = "Hello", bigText = "Hello"))
    }

    @Test
    fun `the newest chat message comes first and is trimmed`() {
        assertEquals("wake up\n2 new messages", text(message = "  wake up \n", summary = "2 new messages"))
    }

    @Test
    fun `of an inbox's lines only the newest, the last one, counts`() {
        // older lines would fire a rule again with every new, unrelated one
        assertEquals("2 new\nBob: hello", text(text = "2 new", lines = arrayOf("Anna: wake up", " Bob: hello ")))
        assertEquals("2 new", text(text = "2 new", lines = emptyArray()))
        assertEquals("2 new", text(text = "2 new", lines = arrayOf("Anna: wake up", null)))
    }

    @Test
    fun `other kinds of text, as apps give it with styling, count as their letters`() {
        assertEquals("wake up\nnow", text(message = StringBuilder("wake up"), lines = arrayOf(StringBuilder(" now "))))
        assertEquals("ping", text(ticker = StringBuilder(" ping ")))
    }

    @Test
    fun `the ticker counts only when nothing else says anything`() {
        assertEquals("ticker", text(ticker = " ticker "))
        assertEquals("ticker", text(message = "  ", lines = arrayOf(""), ticker = "ticker"))
        assertEquals("text", text(text = "text", ticker = "ticker"))
        assertEquals("sub", text(subText = "sub", ticker = "ticker"))
        assertEquals("message", text(message = "message", ticker = "ticker"))
        assertEquals("line", text(lines = arrayOf("line"), ticker = "ticker"))
    }

    @Test
    fun `nothing at all makes an empty text`() {
        assertEquals("", text())
        assertEquals("", text(message = "", ticker = " "))
    }
}
