package io.github.niklasvelo.wakeonnoti.data

/**
 * Where a new entry goes in the log (AutoAI task #1438). The log keeps 200 entries. With "Log incoming
 * notifications" on, a music player whose notification gets new words with every track (or a
 * navigation app, a download, every few seconds) used to add an entry each time and so pushed
 * everything else out, the rules that fired and the problems included, within minutes.
 *
 * Now an entry with a [LogEntry.key] stands for every update of that notification: the next update
 * takes its place at the top, with the newest title and text, one more in [LogEntry.count] and the
 * [LogEntry.first] it had. So such a notification holds one entry, however often it changes, and
 * nothing else makes way for it. Which notifications get a key is [NotiEvent.logKey]'s to say: those
 * that stay (ongoing, or a foreground service's), never a call. An entry without a key is one of its
 * own, as before.
 *
 * No Android in here, so tests reach it.
 */
object LogMerge {
    /** [entries] (newest first) with [entry] added: at most [max] of them. */
    fun add(entries: List<LogEntry>, entry: LogEntry, max: Int): List<LogEntry> {
        val i = if (entry.key.isEmpty()) -1 else entries.indexOfFirst { it.key == entry.key }
        if (i < 0) return (listOf(entry) + entries).take(max)
        val was = entries[i]
        val merged = entry.copy(count = was.count + 1, first = was.first)
        return (listOf(merged) + entries.subList(0, i) + entries.subList(i + 1, entries.size)).take(max)
    }
}
