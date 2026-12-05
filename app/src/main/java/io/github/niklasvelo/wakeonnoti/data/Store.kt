package io.github.niklasvelo.wakeonnoti.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import io.github.niklasvelo.wakeonnoti.engine.label
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Rules and settings, in filesDir/config.json. Everything (UI, listener, alarm)
 * runs in one process, so this singleton is the only copy. Writes go through a
 * single thread in call order, so the file always ends at the newest state.
 * [ConfigKeeper] does the reading and writing, and looks after the case that the
 * file cannot be read.
 *
 * The file lives in the app's private storage, which an in-place update keeps:
 * that is why the self-updater never has to migrate anything.
 *
 * [prefs] is this phone's own state (the doctor's memory, the update check). Android's
 * backup carries only [FILE] to a new phone, never [prefs] nor the copies of [FILE]
 * (res/xml/data_extraction_rules.xml, BackupRulesTest), nor [SECRETS]: the webhooks'
 * passwords and tokens, which [FILE] and exports only name ([Credentials]).
 */
object Store {
    private const val TAG = "Store"
    /** The rules and settings - the one file Android's backup carries to a new phone. */
    const val FILE = "config.json"
    /** The state of the last load or save that worked. */
    const val LAST_GOOD = "config.lastgood.json"
    /** [LAST_GOOD] as it was when [FILE] could not be read, until the user restores or discards it. */
    const val SET_ASIDE = "config.restore.json"
    /** A copy of a [FILE] that could not be read, for analysis. */
    const val BROKEN = "config.broken.json"
    /** The webhooks' passwords and tokens, which [FILE] only names. Never in Android's backup nor an export. */
    const val SECRETS = "secrets.json"
    /** A [FILE] from a newer version as it was before the user had this one write over it. */
    const val NEWER = "config.newer.json"
    private lateinit var keeper: ConfigKeeper
    lateinit var prefs: SharedPreferences
        private set
    /** The times every notification moves, in [prefs], written at most once a minute. */
    val stamps by lazy {
        Stamps(object : Stamps.State {
            override fun getLong(key: String) = if (prefs.contains(key)) prefs.getLong(key, 0) else null
            override fun putLongs(values: Map<String, Long>) =
                prefs.edit().apply { values.forEach { (key, time) -> putLong(key, time) } }.apply()
        })
    }
    /** How often this phone has booted (Settings.Global.BOOT_COUNT), -1 if Android does not say: tells a [Moment] a reboot. */
    var bootCount = -1
        private set

    /** Now, by both clocks: what a pause that must not last until a clock set back has caught up is measured from. */
    fun now() = Moment(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount)
    private val io = Executors.newSingleThreadExecutor()
    private val state = MutableStateFlow(Config())
    private val unreadableState = MutableStateFlow(false)
    private val restorableState = MutableStateFlow<Config?>(null)
    private val fromNewerState = MutableStateFlow(false)

    val config: StateFlow<Config> = state
    val rules get() = state.value.rules
    val settings get() = state.value.settings
    /** [FILE] could not be read at this start, and nothing was saved over it since. */
    val unreadable: StateFlow<Boolean> = unreadableState
    /** The state from before [FILE] could not be read, kept across starts; null: none. */
    val restorable: StateFlow<Config?> = restorableState
    /** [FILE] is from a newer version and left as it is: no change made here is kept ([ConfigKeeper.fromNewer]). */
    val fromNewer: StateFlow<Boolean> = fromNewerState

    /** After EventLog.init: this reports there. Not through [io], nothing else is writing yet. */
    fun init(context: Context) {
        val dir = context.filesDir
        fun slot(name: String) = AtomicSlot(File(dir, name))
        keeper = ConfigKeeper(slot(FILE), slot(LAST_GOOD), slot(SET_ASIDE), slot(BROKEN), slot(SECRETS), slot(NEWER))
        prefs = context.getSharedPreferences("state", Context.MODE_PRIVATE)
        // Settings here is this package's own, hence the full name. Nothing worth failing a start over
        bootCount = runCatching {
            android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        val loaded = keeper.load()
        state.value = loaded.config
        restorableState.value = keeper.restorable()
        fromNewerState.value = loaded.fromNewer
        loaded.notice?.let { EventLog.error(it) }
        loaded.problem?.let(::report)
        if (loaded.fromNewer) reportNewer()
        reportMissing(loaded.missing)
    }

    private fun reportNewer() {
        Log.w(TAG, "$FILE has a format newer than ${Config.FORMAT}: left as it is")
        EventLog.error(
            "Your settings are from a newer WakeOnNoti",
            "$FILE was written by a newer version. It is left as it is, so changes made now are not saved. " +
                "What this version does not know is ignored, so rules may behave differently. Update WakeOnNoti.",
        )
    }

    private fun report(problem: ConfigKeeper.Problem) {
        unreadableState.value = true
        // never the exception: org.json quotes the whole file in its message
        Log.e(TAG, "$FILE unreadable: ${problem.reason}")
        val before = restorableState.value
        EventLog.error(
            "Your rules could not be loaded",
            "$FILE: ${problem.reason}. No rule can fire.\n" +
                if (before != null) "Settings can restore the last good state: ${before.rules.joinToString(", ") { "\"${it.label}\"" }}."
                else "There is no earlier state to restore; import an export if you have one.",
        )
    }

    fun update(change: (Config) -> Config) {
        state.update(change)
        io.execute { if (keeper.save(state.value)) unreadableState.value = false }  // always the newest state
    }

    fun updateSettings(change: (Settings) -> Settings) = update { it.copy(settings = change(it.settings)) }

    fun saveRule(rule: Rule) = update { c ->
        val i = c.rules.indexOfFirst { it.id == rule.id }
        c.copy(rules = if (i < 0) c.rules + rule else c.rules.toMutableList().also { it[i] = rule })
    }

    fun deleteRule(id: String) = update { c -> c.copy(rules = c.rules.filterNot { it.id == id }) }

    /** Rules with a webhook password or token that did not come along: the log says which. */
    private fun reportMissing(rules: List<Rule>) {
        if (rules.isEmpty()) return
        EventLog.error(
            "Webhook passwords and tokens to enter again",
            "Backups and exports leave them out, and this phone does not have them. Their webhooks are not " +
                "sent until you open the rule and replace each {secret:…} with the password or token: " +
                rules.joinToString(", ") { "\"${it.label}\"" } + ".",
        )
    }

    /**
     * The rules and settings as a file to keep: webhook passwords and tokens only named, as in
     * [FILE]. Through [io], so that it comes after every save and sees what they kept. While [FILE]
     * is from a newer version it is that file; null if it cannot be given out ([ConfigKeeper.exportText]).
     */
    fun exportJson(): String? = io.submit(Callable { keeper.exportText(state.value) }).get()

    /**
     * Throws on anything that is not a settings export, before touching the current config.
     * Passwords and tokens this phone still has are filled in; [Config] says which are missing.
     * It also replaces a [FILE] from a newer version ([replace]); [fromNewer] stays true if that failed.
     * A file from a newer version is read as far as this one knows it: the screen asks before.
     */
    fun importJson(text: String): Config {
        val json = JSONObject(text)
        val parsed = Config.fromJson(json)
        val imported = io.submit(Callable { keeper.reveal(parsed) }).get()
        if (fromNewerState.value) replace(imported) else update { imported }
        AutoAiLeftovers.notice(json)?.let { EventLog.error(it) }
        if (Config.isNewer(json)) {
            EventLog.error(
                "Imported a file from a newer WakeOnNoti",
                "What this version does not know was left out. The file you imported is unchanged: import it " +
                    "again after updating.",
            )
        }
        reportMissing(imported.rules.filter { Credentials.missing(it) })
        return imported
    }

    /**
     * The user's say-so over a [FILE] from a newer version: [config] takes its place, and a copy of
     * it stays in [NEWER]. Waits for the write: false means it was not written, and [FILE] is as it was.
     */
    fun replace(config: Config = state.value): Boolean {
        state.value = config
        val written = io.submit(Callable { keeper.replace(config) }).get()
        if (written) {
            fromNewerState.value = false
            unreadableState.value = false
            EventLog.info("Replaced the settings file of a newer version", "A copy of it stays on this phone ($NEWER).")
        } else {
            EventLog.error("The settings file of a newer version could not be replaced", "It is as it was. Is the phone's storage full?")
        }
        return written
    }

    /**
     * Replaces everything by [restorable]. Waits for the write, so that the answer is true:
     * false means it could not be written, and nothing changed.
     */
    fun restore(): Boolean {
        val before = io.submit(Callable { keeper.restore() }).get() ?: return false
        state.value = before
        unreadableState.value = false
        restorableState.value = null
        fromNewerState.value = false  // restoring replaces such a file too
        EventLog.info("Restored the last good state", "Rules: ${before.rules.size}")
        return true
    }

    /** The user does not want [restorable] and goes on with what is there now. */
    fun discardRestorable() {
        restorableState.value = null
        io.execute { if (keeper.discard(state.value)) unreadableState.value = false }
    }

    /** AtomicFile behind [Slot]: a crash in the middle of a write leaves the file as it was. */
    private class AtomicSlot(base: File) : Slot {
        private val file = AtomicFile(base)

        override fun read(): ByteArray? = try {
            file.readFully()
        } catch (e: FileNotFoundException) {
            // also what a file gives that is there and cannot be opened
            if (file.baseFile.exists()) throw e else null
        }

        override fun write(bytes: ByteArray): Boolean {
            val out = try {
                file.startWrite()
            } catch (e: Exception) {
                Log.e(TAG, "cannot open ${file.baseFile.name} for writing", e)
                return false
            }
            return try {
                out.write(bytes)
                file.finishWrite(out)
                true
            } catch (e: Exception) {
                file.failWrite(out)
                Log.e(TAG, "writing ${file.baseFile.name} failed", e)
                false
            }
        }

        override fun delete() = file.delete()
    }
}
