package io.github.niklasvelo.wakeonnoti.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class LogKind { NOTIFICATION, FIRED, INFO, ERROR }

data class LogEntry(
    val time: Long,
    val kind: LogKind,
    val title: String,
    val text: String = "",
    /** Package of the notification this entry is about, if any. */
    val pkg: String = "",
    /**
     * The notification's key if this entry stands for every update of it ([NotiEvent.logKey]): the next
     * one takes its place instead of adding an entry ([LogMerge]). Empty: an entry of its own.
     */
    val key: String = "",
    /** How many posts of that notification this entry stands for; it shows the newest. */
    val count: Int = 1,
    /** When the first of them came. */
    val first: Long = time,
) {
    fun toJson(): JSONObject = JSONObject().put("time", time).put("kind", kind.name)
        .put("title", title).put("text", text).put("pkg", pkg).apply {
            if (key.isNotEmpty()) put("key", key)
            if (count > 1) put("count", count).put("first", first)
        }

    companion object {
        /** As [toJson] writes it; an entry from before #1438 (no key, count, first) is one of its own. */
        fun fromJson(o: JSONObject): LogEntry {
            val time = o.getLong("time")
            return LogEntry(
                time = time,
                kind = LogKind.valueOf(o.getString("kind")),
                title = o.optString("title"),
                text = o.optString("text"),
                pkg = o.optString("pkg"),
                key = o.optString("key"),
                count = o.optInt("count", 1).coerceAtLeast(1),
                first = o.optLong("first", time),
            )
        }
    }
}

/**
 * What the listener saw and what the rules did. This is the first place to look
 * when an alarm did not fire: no NOTIFICATION entry means Android never delivered
 * it; an entry without a FIRED line means no rule matched.
 * Kept on the device only (filesDir/log.json), newest first, [MAX] entries. Held in memory and written
 * in batches ([LogWrites]): what the app shows is the memory, so it is always current. The updates of
 * a notification that stays (a music player) are one entry ([LogMerge]).
 */
object EventLog {
    private const val MAX = 200
    private lateinit var file: AtomicFile
    private val io = Executors.newSingleThreadScheduledExecutor()
    private val state = MutableStateFlow<List<LogEntry>>(emptyList())
    private val writes = LogWrites(
        now = { System.nanoTime() / 1_000_000 },  // the clock the executor waits by
        schedule = { delayMs, run -> io.schedule(run, delayMs, TimeUnit.MILLISECONDS) },
        write = ::save,
    )
    val entries: StateFlow<List<LogEntry>> = state

    fun init(context: Context) {
        file = AtomicFile(File(context.filesDir, "log.json"))
        state.value = runCatching {
            val arr = JSONArray(String(file.readFully(), Charsets.UTF_8))
            (0 until arr.length()).map { i ->
                // up to 0.4.1 a webhook's entry held its whole URL; the next save writes it masked
                Credentials.maskOldEntry(LogEntry.fromJson(arr.getJSONObject(i)))
            }
        }.getOrDefault(emptyList())
    }

    /**
     * [key]: a notification whose updates are one entry ([NotiEvent.logKey], [LogMerge]); the entry
     * of its last update makes way for this one.
     */
    fun add(kind: LogKind, title: String, text: String = "", pkg: String = "", key: String = "") {
        val entry = LogEntry(System.currentTimeMillis(), kind, title, text.take(2000), pkg, key)
        state.update { LogMerge.add(it, entry, MAX) }
        writes.added(kind)
    }

    fun info(title: String, text: String = "") = add(LogKind.INFO, title, text)
    fun error(title: String, text: String = "") = add(LogKind.ERROR, title, text)

    fun clear() {
        state.value = emptyList()
        writes.changed()
    }

    /**
     * Writes what waits now, on the log's own thread: for the moments after which the process may end
     * without another word ([LogWrites]). [waitMs]: how long to wait for that write, for a caller that
     * ends the process itself. Never throws.
     */
    fun flush(waitMs: Long = 0) {
        if (!::file.isInitialized) return
        try {
            writes.flush()
            // the thread runs what is due in order: once this has run, so has the write
            if (waitMs > 0) io.submit {}.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            // not written in time, or interrupted: the caller goes on all the same
        }
    }

    private fun save() {
        val arr = JSONArray()
        state.value.forEach { arr.put(it.toJson()) }
        val out = runCatching { file.startWrite() }.getOrNull() ?: return
        try {
            out.write(arr.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (_: Exception) {
            file.failWrite(out)
        }
    }
}
