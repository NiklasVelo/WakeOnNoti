package io.github.niklasvelo.wakeonnoti.data

import android.content.Context
import android.content.SharedPreferences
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
 * (res/xml/data_extraction_rules.xml, BackupRulesTest).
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
    private lateinit var keeper: ConfigKeeper
    lateinit var prefs: SharedPreferences
        private set
    private val io = Executors.newSingleThreadExecutor()
    private val state = MutableStateFlow(Config())
    private val unreadableState = MutableStateFlow(false)
    private val restorableState = MutableStateFlow<Config?>(null)

    val config: StateFlow<Config> = state
    val rules get() = state.value.rules
    val settings get() = state.value.settings
    /** [FILE] could not be read at this start, and nothing was saved over it since. */
    val unreadable: StateFlow<Boolean> = unreadableState
    /** The state from before [FILE] could not be read, kept across starts; null: none. */
    val restorable: StateFlow<Config?> = restorableState

    /** After EventLog.init: this reports there. Not through [io], nothing else is writing yet. */
    fun init(context: Context) {
        val dir = context.filesDir
        fun slot(name: String) = AtomicSlot(File(dir, name))
        keeper = ConfigKeeper(slot(FILE), slot(LAST_GOOD), slot(SET_ASIDE), slot(BROKEN))
        prefs = context.getSharedPreferences("state", Context.MODE_PRIVATE)
        val loaded = keeper.load()
        state.value = loaded.config
        restorableState.value = keeper.restorable()
        loaded.notice?.let { EventLog.error(it) }
        loaded.problem?.let(::report)
    }

    private fun report(problem: ConfigKeeper.Problem) {
        unreadableState.value = true
        Log.e(TAG, "$FILE unreadable: ${problem.reason}", problem.cause)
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

    fun exportJson(): String = state.value.toJson().toString(2)

    /** Throws on anything that is not a settings export, before touching the current config. */
    fun importJson(text: String): Config {
        val json = JSONObject(text)
        val imported = Config.fromJson(json)
        update { imported }
        AutoAiLeftovers.notice(json)?.let { EventLog.error(it) }
        return imported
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
