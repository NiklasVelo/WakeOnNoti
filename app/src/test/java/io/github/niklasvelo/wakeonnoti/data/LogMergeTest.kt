package io.github.niklasvelo.wakeonnoti.data

import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A notification that stays and keeps changing (a music player) is one entry in the log and pushes
 * nothing else out of its 200 (AutoAI task #1438).
 */
class LogMergeTest {
    private val max = 200
    private var clock = 1_000_000L
    private var entries = emptyList<LogEntry>()

    /** What RuleEngine logs for a notification, at [clock]. */
    private fun log(e: NotiEvent) {
        add(LogEntry(clock, LogKind.NOTIFICATION, "${e.appName}: ${e.title}", e.text, e.pkg, e.logKey))
    }

    private fun add(entry: LogEntry) {
        entries = LogMerge.add(entries, entry, max)
    }

    private fun add(kind: LogKind, title: String) = add(LogEntry(clock, kind, title))

    /** A music player's notification as Android 15 hands it over: a foreground service's, not ongoing. */
    private fun player(track: Int) = NotiEvent(
        pkg = "com.example.player", appName = "Player", title = "Track $track", text = "Artist $track",
        key = "0|com.example.player|1|null|10123", foregroundService = true,
    )

    private fun chat(text: String) = NotiEvent(
        pkg = "com.example.chat", appName = "Chat", title = "Anna", text = text,
        key = "0|com.example.chat|7|null|10200", stamp = clock,
    )

    private fun titles() = entries.map { it.title }

    @Test
    fun `a music player's stream leaves the rules that fired, the problems and the other notifications`() {
        log(chat("wake up"))
        add(LogKind.FIRED, "\"Wake\" → Alarm")
        add(LogKind.ERROR, "\"Hook\": Webhook failed")
        add(LogKind.INFO, "Listening for notifications")
        val firstUpdate = clock + 3_000
        // new words every 3 s for over an hour, a rule firing now and then in between
        for (i in 1..1500) {
            clock += 3_000
            log(player(i))
            if (i % 500 == 250) add(LogKind.FIRED, "\"Night\" → Alarm $i")
        }
        assertEquals(
            listOf(
                "Player: Track 1500", "\"Night\" → Alarm 1250", "\"Night\" → Alarm 750", "\"Night\" → Alarm 250",
                "Listening for notifications", "\"Hook\": Webhook failed", "\"Wake\" → Alarm", "Chat: Anna",
            ),
            titles(),
        )
        val p = entries.first()
        assertEquals(1500, p.count)
        assertEquals(firstUpdate, p.first)
        assertEquals(clock, p.time)
        assertEquals("Artist 1500", p.text)
    }

    @Test
    fun `before, the same stream pushed everything else out`() {
        log(chat("wake up"))
        add(LogKind.FIRED, "\"Wake\" → Alarm")
        for (i in 1..max) {
            clock += 3_000
            add(LogEntry(clock, LogKind.NOTIFICATION, "Player: Track $i", pkg = "com.example.player"))
        }
        assertEquals(max, entries.size)
        assertTrue(entries.all { it.title.startsWith("Player") })
    }

    @Test
    fun `an update takes the place of its entry, at the top, and the others keep their order`() {
        log(player(1))
        val first = clock
        clock += 10_000
        add(LogKind.FIRED, "A")
        log(chat("hello"))
        add(LogKind.ERROR, "B")
        clock += 10_000
        log(player(2))
        assertEquals(listOf("Player: Track 2", "B", "Chat: Anna", "A"), titles())
        assertEquals(2, entries[0].count)
        assertEquals(first, entries[0].first)
        assertEquals(clock, entries[0].time)
    }

    @Test
    fun `an ongoing notification is one entry too`() {
        val nav = NotiEvent(pkg = "com.example.maps", appName = "Maps", title = "", text = "", key = "0|maps|3|null|1", ongoing = true)
        for (m in 500 downTo 100 step 100) log(nav.copy(title = "In $m m turn left"))
        assertEquals(listOf("Maps: In 100 m turn left"), titles())
        assertEquals(5, entries[0].count)
    }

    @Test
    fun `two notifications of one app are two entries`() {
        val download = NotiEvent(pkg = "com.example.files", appName = "Files", title = "a.zip", text = "10 %", key = "k1", ongoing = true)
        log(download)
        log(download.copy(key = "k2", title = "b.zip"))
        log(download.copy(text = "20 %"))
        log(download.copy(key = "k2", title = "b.zip", text = "20 %"))
        assertEquals(listOf("Files: b.zip", "Files: a.zip"), titles())
        assertEquals(listOf(2, 2), entries.map { it.count })
    }

    @Test
    fun `a notification that comes and goes keeps an entry per post, however quick`() {
        log(chat("are you awake?"))
        log(chat("wake up!"))
        val mail = NotiEvent(pkg = "com.example.mail", appName = "Mail", title = "2 new", text = "", key = "m")
        log(mail)
        log(mail.copy(title = "3 new"))
        assertEquals(listOf("Mail: 3 new", "Mail: 2 new", "Chat: Anna", "Chat: Anna"), titles())
        assertTrue(entries.all { it.count == 1 && it.key.isEmpty() })
    }

    @Test
    fun `a call's posts keep their own entries`() {
        val ringing = NotiEvent(
            pkg = "com.example.dialer", appName = "Phone", title = "Anna", text = "Incoming call", key = "call",
            ongoing = true, foregroundService = true, callType = NotiEvent.CALL_INCOMING, category = NotiEvent.CATEGORY_CALL,
        )
        log(ringing)
        log(ringing.copy(text = "Ongoing call", callType = NotiEvent.CALL_ONGOING, chronometer = true))
        assertEquals(2, entries.size)
        // a phone app that leaves the category out still says CallStyle
        assertEquals("", ringing.copy(category = "").logKey)
        assertEquals("", ringing.copy(callType = 0).logKey)
        // a missed call, as ongoing as an app may make it
        assertEquals("", ringing.copy(callType = 0, category = NotiEvent.CATEGORY_MISSED_CALL).logKey)
    }

    @Test
    fun `which notifications are one entry`() {
        val plain = NotiEvent(pkg = "p", appName = "P", title = "t", text = "x", key = "k")
        assertEquals("", plain.logKey)
        assertEquals("k", plain.copy(ongoing = true).logKey)
        assertEquals("k", plain.copy(foregroundService = true).logKey)
    }

    @Test
    fun `entries of other kinds never merge`() {
        add(LogKind.FIRED, "same")
        add(LogKind.FIRED, "same")
        add(LogKind.ERROR, "same")
        assertEquals(3, entries.size)
    }

    @Test
    fun `the log keeps 200 entries, whatever merges`() {
        log(player(0))
        repeat(max - 1) { clock += 1; add(LogKind.INFO, "info $it") }
        assertEquals(max, entries.size)
        // the oldest, the player's, comes to the top: nothing goes
        clock += 1
        log(player(1))
        assertEquals(max, entries.size)
        assertEquals("Player: Track 1", entries.first().title)
        assertEquals("info 0", entries.last().title)
        // a new entry pushes the oldest out, as before
        add(LogKind.INFO, "new")
        assertEquals(max, entries.size)
        assertEquals("info 1", entries.last().title)
        // once the player's entry is gone, its next update starts a new one
        repeat(max) { add(LogKind.INFO, "more $it") }
        assertFalse(titles().any { it.startsWith("Player") })
        log(player(2))
        assertEquals(1, entries.first().count)
    }

    @Test
    fun `log json keeps the count, and reads entries from before`() {
        log(player(1))
        val first = clock
        clock += 5_000
        log(player(2))
        val saved = entries.first().toJson()
        assertEquals(setOf("time", "kind", "title", "text", "pkg", "key", "count", "first"), saved.keySet())
        val read = LogEntry.fromJson(JSONObject(saved.toString()))
        assertEquals(entries.first(), read)

        // after a restart the next update counts on
        entries = listOf(read)
        clock += 5_000
        log(player(3))
        assertEquals(3, entries.first().count)
        assertEquals(first, entries.first().first)

        // an entry of its own writes nothing more than before #1438
        val plain = LogEntry(7, LogKind.FIRED, "t", "x", "p")
        assertEquals(setOf("time", "kind", "title", "text", "pkg"), plain.toJson().keySet())
        // and one from before #1438 reads as one of its own, first = its time
        val old = LogEntry.fromJson(JSONObject("""{"time": 42, "kind": "NOTIFICATION", "title": "a", "text": "b", "pkg": "c"}"""))
        assertEquals(LogEntry(42, LogKind.NOTIFICATION, "a", "b", "c", key = "", count = 1, first = 42), old)
    }
}
