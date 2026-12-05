package io.github.niklasvelo.wakeonnoti.engine

import org.junit.Assert.assertEquals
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
    fun `a part that a longer one already holds is left out`() {
        assertEquals("Anna Beispiel", title(title = "Anna", bigTitle = "Anna Beispiel", sender = "Anna"))
        // by its letters alone, also in the middle of a word
        assertEquals("Annabell's party", title(conversation = "Annabell's party", sender = "Anna"))
        // case is part of the letters
        assertEquals("ANNA · anna", title(title = "ANNA", bigTitle = "anna"))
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
