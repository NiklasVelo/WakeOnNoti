package io.github.niklasvelo.wakeonnoti.actions

/**
 * Whether a text is a JSON object or array, strictly by RFC 8259. org.json cannot say: it reads
 * unquoted words and ignores what follows the first value ("[0] 0: 0" is an array to it), and
 * Android's copy is not the one the unit tests run on.
 */
internal object StrictJson {
    fun isObjectOrArray(text: String): Boolean = Reader(text).document()

    // [0-9], not \d: on Android \d takes the digits of every script
    private val scalar = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?|true|false|null")
    private val escape = Regex("[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}")

    private class Reader(private val s: String) {
        private var i = 0

        fun document(): Boolean {
            space()
            val container = i < s.length && (s[i] == '{' || s[i] == '[')
            if (!container || !value()) return false
            space()
            return i == s.length
        }

        private fun value(): Boolean = when {
            eat('{') -> items('}') { string() && eat(':') && value() }
            eat('[') -> items(']') { value() }
            else -> string() || take(scalar)
        }

        /** The rest of an object or array, after its opening bracket. */
        private fun items(close: Char, item: () -> Boolean): Boolean {
            if (eat(close)) return true
            do {
                if (!item()) return false
            } while (eat(','))
            return eat(close)
        }

        private fun string(): Boolean {
            if (!eat('"')) return false
            while (i < s.length) {
                val c = s[i++]
                if (c == '"') return true
                if (c < ' ' || (c == '\\' && !take(escape))) return false
            }
            return false
        }

        private fun space() {
            while (i < s.length && s[i] in " \t\r\n") i++
        }

        /** Takes [c] if it comes next, after any whitespace. */
        private fun eat(c: Char): Boolean {
            space()
            if (i >= s.length || s[i] != c) return false
            i++
            return true
        }

        private fun take(token: Regex): Boolean {
            val match = token.matchAt(s, i) ?: return false
            i = match.range.last + 1
            return true
        }
    }
}
