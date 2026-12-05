package io.github.niklasvelo.wakeonnoti.data

import org.json.JSONObject

/** One file, as [ConfigKeeper] needs it. [Store] puts AtomicFile behind it. */
interface Slot {
    /** Null: there is no such file. Throws if it is there and cannot be read. */
    fun read(): ByteArray?

    /** All or nothing: false leaves what was there. */
    fun write(bytes: ByteArray): Boolean

    fun delete()
}

/**
 * Reading and writing config.json, and what keeps an unreadable one from ending in an app without
 * rules and without a word. No Android in here, so that tests reach it; [Store] runs it.
 *
 * - [lastGood] follows config.json: the same state, written after every load and save that worked.
 * - When config.json cannot be read, the app runs without rules, and the next save (a switch in
 *   Settings is enough) becomes the new last good state. So what [lastGood] holds is first set
 *   aside in [setAside], which stays until the user restores or discards it.
 * - [broken] gets the unreadable file itself, for analysis. It is nothing to restore from.
 * - [vault] holds the webhooks' passwords and tokens. config.json, the one file Android's backup
 *   carries, only names them by a marker ([Credentials.split]); [load] fills them back in. A
 *   marker the vault does not know (a backup restored on another phone) stays: that webhook is
 *   not sent until its password or token is entered again ([Loaded.missing]). The copies above
 *   stay on this phone, so they keep the values themselves.
 *
 * Not thread safe: [Store] calls [load] before anything else and the rest from one thread.
 */
class ConfigKeeper(
    private val current: Slot,
    private val lastGood: Slot,
    private val setAside: Slot,
    private val broken: Slot,
    private val vault: Slot,
) {
    class Problem(
        /**
         * Fit for any log, logcat included: nothing of the file. Never the exception's message:
         * org.json quotes the whole file there, and one written before the vault holds tokens.
         */
        val reason: String,
    )

    class Loaded(
        val config: Config,
        /** Null: config.json was read, or there never was one. */
        val problem: Problem? = null,
        /** What the log says was taken out of a file from 0.2.9 or older ([AutoAiLeftovers]). */
        val notice: String? = null,
        /** Rules with a webhook password or token this phone does not have ([Credentials.missing]). */
        val missing: List<Rule> = emptyList(),
    )

    /** A state that could not be written to [setAside] yet. Until it is, [lastGood] stays as it is. */
    private var unwritten: Config? = null

    /** The passwords and tokens by their marker: what [vault] holds. */
    private var secrets: Map<String, String> = emptyMap()

    /** Never throws. A config.json that cannot be read is left as it is. */
    fun load(): Loaded {
        secrets = readVault()
        val bytes = try {
            current.read()
        } catch (e: Exception) {
            return lost(Problem("it could not be opened (${e.javaClass.simpleName})"))
        }
        if (bytes == null) {
            // no file and none before: a fresh install. One that had rules and is gone is a loss.
            return if (parse(lastGood)?.rules.isNullOrEmpty()) Loaded(Config()) else lost(Problem("the file is gone"))
        }
        val json: JSONObject
        val stored: Config
        try {
            json = JSONObject(String(bytes, Charsets.UTF_8))
            stored = Config.fromJson(json)
        } catch (e: Exception) {
            broken.write(withoutOldToken(bytes))
            return lost(Problem("it is damaged or not a settings file (${e.javaClass.simpleName}, ${bytes.size} bytes)"))
        }
        val config = Credentials.reveal(stored, secrets)
        // A file from 0.2.9 or older keeps what AutoAiLeftovers lists until the next save, which may
        // be weeks away, so this one happens now; and so does one written before the vault, or an old
        // backup restored, with its webhooks' passwords and tokens (Android would back them up again).
        // That is also what makes it run once: the next start finds nothing, and one that failed is
        // simply repeated. Only ever after a successful read: a config that did not load must not be
        // saved over the rules.
        val old = AutoAiLeftovers.inConfig(json)
        val written = (old || Credentials.inline(stored)) && writeCurrent(config)
        val notice = if (old && written) AutoAiLeftovers.notice(json) else null
        keepAsGood(config)
        return Loaded(config, notice = notice, missing = config.rules.filter { Credentials.missing(it) })
    }

    /** False: config.json could not be written. The last good state then stays too. */
    fun save(config: Config): Boolean {
        if (!writeCurrent(config)) return false
        keepAsGood(config)
        return true
    }

    /**
     * [config] as an export: its passwords and tokens only named, as in config.json. Only this
     * phone's vault fills them back in ([reveal]); anywhere else they are entered again.
     */
    fun export(config: Config): Config = Credentials.split(config, secrets).first

    /** An imported [config] with what this phone knows filled in. */
    fun reveal(config: Config): Config = Credentials.reveal(config, secrets)

    /**
     * config.json gets [config] with its passwords and tokens as markers, and [vault] their values
     * first: a config.json naming a marker the vault does not hold would lose that value. Until the
     * new config.json is written, the vault keeps what the old one names too; after that, a token
     * no rule uses any more goes.
     */
    private fun writeCurrent(config: Config): Boolean {
        val (stored, used) = Credentials.split(config, secrets)
        val both = secrets + used
        if (both != secrets) {
            if (!vault.write(encodeVault(both))) return false
            secrets = both
        }
        if (!current.write(encode(stored))) return false
        // if this one fails, the vault holds one token too many, which the next save takes out
        if (secrets != used && vault.write(encodeVault(used))) secrets = used
        return true
    }

    /** What can be brought back since config.json could not be read; null: nothing. */
    fun restorable(): Config? = unwritten ?: parse(setAside)

    /**
     * Writes [restorable] as the config and returns it. Only a write that worked gives the copy up:
     * null means there was nothing to restore, or it could not be written and is still there.
     */
    fun restore(): Config? {
        val before = restorable() ?: return null
        if (!save(before)) return null
        drop()
        return before
    }

    /**
     * The user does not want the state from before and goes on with [config]. Saved, or the next
     * start would find the same unreadable file and set the same state aside again.
     * False: config.json could not be written.
     */
    fun discard(config: Config): Boolean {
        drop()
        return save(config)
    }

    private fun drop() {
        unwritten = null
        setAside.delete()
    }

    private fun lost(problem: Problem): Loaded {
        val good = parse(lastGood)
        if (good != null && good.rules.isNotEmpty()) {
            val keep = merged(restorable(), good)
            unwritten = if (setAside.write(encode(keep))) null else keep
        }
        return Loaded(Config(), problem)
    }

    /** A second loss before the first was dealt with: neither one's rules go. */
    private fun merged(older: Config?, newer: Config) = if (older == null) newer else {
        val ids = newer.rules.map { it.id }.toSet()
        newer.copy(rules = older.rules.filterNot { it.id in ids } + newer.rules)
    }

    private fun keepAsGood(config: Config) {
        unwritten?.let { if (setAside.write(encode(it))) unwritten = null }
        // while the state from before is not set aside, the last good file is its only copy
        if (unwritten != null) return
        // never the file's own bytes: an old one holds what AutoAiLeftovers takes out
        val bytes = encode(config)
        // unchanged at most starts: then reading it is all that happens
        if (!bytes.contentEquals(runCatching { lastGood.read() }.getOrNull())) lastGood.write(bytes)
    }

    /** Null for no file and for one that does not read. */
    private fun parse(slot: Slot): Config? = runCatching {
        slot.read()?.let { Config.fromJson(JSONObject(String(it, Charsets.UTF_8))) }
    }.getOrNull()

    private fun encode(config: Config) = config.toJson().toString(2).toByteArray(Charsets.UTF_8)

    /** Empty for no vault and for one that does not read: its markers then stay, as on a new phone. */
    private fun readVault(): Map<String, String> = runCatching {
        val o = vault.read()?.let { JSONObject(String(it, Charsets.UTF_8)).getJSONObject("secrets") }
        o?.keys()?.asSequence()?.associateWith { o.getString(it) }
    }.getOrNull() ?: emptyMap()

    private fun encodeVault(secrets: Map<String, String>): ByteArray {
        val o = JSONObject()
        secrets.toSortedMap().forEach { (id, value) -> o.put(id, value) }
        return JSONObject().put("format", 1).put("secrets", o).toString(2).toByteArray(Charsets.UTF_8)
    }

    /** The copy for analysis must not bring back the token AutoAiCleanup removed. Else byte for byte. */
    private fun withoutOldToken(bytes: ByteArray): ByteArray {
        val text = String(bytes, Charsets.UTF_8)
        val clean = AutoAiLeftovers.withoutToken(text)
        return if (clean == text) bytes else clean.toByteArray(Charsets.UTF_8)
    }
}
