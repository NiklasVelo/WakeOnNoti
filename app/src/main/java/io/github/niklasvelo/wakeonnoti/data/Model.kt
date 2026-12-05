package io.github.niklasvelo.wakeonnoti.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Which part of the notification the keywords are searched in. */
enum class MatchField { ANYWHERE, TITLE, TEXT }

/** ANY: one keyword is enough. ALL: every keyword must appear. REGEX: keywords are patterns. */
enum class MatchMode { ANY, ALL, REGEX }

data class Rule(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val enabled: Boolean = true,
    /** Package names; empty = any app. */
    val apps: List<String> = emptyList(),
    /** Contacts picked from the phone, and numbers typed in; empty = from anyone. One of them must fit (ContactMatch). */
    val contacts: List<RuleContact> = emptyList(),
    val field: MatchField = MatchField.ANYWHERE,
    val mode: MatchMode = MatchMode.ANY,
    /** Empty = every notification from [apps] matches. */
    val keywords: List<String> = emptyList(),
    val excludes: List<String> = emptyList(),
    val caseSensitive: Boolean = false,
    /** Holds for plain words: [keywords] unless they are patterns, and [excludes] in every mode. */
    val wholeWord: Boolean = false,
    /** Ongoing notifications (music players, navigation, timers) and those of a foreground
     *  service never fire this rule. */
    val skipOngoing: Boolean = false,
    /** Minimum seconds between two firings of this rule; 0 = no limit. */
    val cooldownSec: Int = 0,
    val actions: List<RuleAction> = listOf(RuleAction.Alarm()),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("enabled", enabled)
        .put("apps", JSONArray(apps))
        .put("contacts", JSONArray(contacts.map { it.toJson() }))
        .put("field", field.name)
        .put("mode", mode.name)
        .put("keywords", JSONArray(keywords))
        .put("excludes", JSONArray(excludes))
        .put("caseSensitive", caseSensitive)
        .put("wholeWord", wholeWord)
        .put("skipOngoing", skipOngoing)
        .put("cooldownSec", cooldownSec)
        .put("actions", JSONArray(actions.map { it.toJson() }))

    companion object {
        fun fromJson(o: JSONObject) = Rule(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = o.optString("name"),
            enabled = o.optBoolean("enabled", true),
            apps = o.optJSONArray("apps").strings(),
            // missing before 0.4.0: from anyone, as those rules always were
            contacts = o.optJSONArray("contacts")?.let { arr ->
                (0 until arr.length()).mapNotNull { RuleContact.fromJson(arr.optJSONObject(it)) }
            } ?: emptyList(),
            field = enumOr(o.optString("field"), MatchField.ANYWHERE),
            mode = enumOr(o.optString("mode"), MatchMode.ANY),
            keywords = o.optJSONArray("keywords").strings(),
            excludes = o.optJSONArray("excludes").strings(),
            caseSensitive = o.optBoolean("caseSensitive", false),
            wholeWord = o.optBoolean("wholeWord", false),
            skipOngoing = o.optBoolean("skipOngoing", false),
            cooldownSec = o.optInt("cooldownSec", 0),
            actions = o.optJSONArray("actions")?.let { arr ->
                (0 until arr.length()).mapNotNull { RuleAction.fromJson(arr.optJSONObject(it)) }
            } ?: emptyList(),
        )
    }
}

/**
 * A contact picked from the phone's contacts, as it was at that moment. WakeOnNoti holds no
 * contacts permission: the picker lets it read the one entry picked, once. So a contact renamed
 * later keeps its old [name] here until it is picked again.
 *
 * A number typed in (0.4.1) is an entry with no name and that one number; ending in "*" it is a
 * prefix, an area or country code ([isNumberPrefix]). 0.4.0 reads such an entry too: a whole
 * number matches there as well, a prefix never does.
 */
data class RuleContact(
    /** The display name, as the phone showed it ("Max Mustermann"). */
    val name: String,
    /** The same name the other way round ("Mustermann, Max"), for phones set to show that; "" if none. */
    val altName: String = "",
    /** The numbers picked, as stored in the contact; picking the same contact again adds one. */
    val numbers: List<String> = emptyList(),
    /** ContactsContract's lookup key; apps that name the contact (the phone app) give it. "" if unknown. */
    val lookupKey: String = "",
) {
    val label get() = name.ifBlank { numbers.firstOrNull()?.let(::numberLabel).orEmpty() }

    /** Typed in, not picked: a number or a prefix and nothing else. */
    val isNumberOnly get() = name.isEmpty() && lookupKey.isEmpty()

    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("altName", altName)
        .put("numbers", JSONArray(numbers))
        .put("lookupKey", lookupKey)

    companion object {
        /** Null for anything that names nobody: such an entry could never fit. */
        fun fromJson(o: JSONObject?): RuleContact? {
            if (o == null) return null
            val c = RuleContact(
                name = o.optString("name").trim(),
                altName = o.optString("altName").trim(),
                numbers = o.optJSONArray("numbers").strings(),
                lookupKey = o.optString("lookupKey").trim(),
            )
            return c.takeIf { it.name.isNotEmpty() || it.numbers.isNotEmpty() || it.lookupKey.isNotEmpty() }
        }
    }
}

/** A typed number that stands for every number starting with it: "+49 30*", "0171*". */
fun isNumberPrefix(number: String) = number.trimEnd().endsWith("*")

/** How a typed number reads: a prefix as "030…". */
fun numberLabel(number: String) =
    if (isNumberPrefix(number)) number.trimEnd().trimEnd('*').trimEnd() + "…" else number

sealed class RuleAction {
    abstract fun toJson(): JSONObject

    /** Loops a sound on the alarm stream (so silent mode does not mute it) until stopped. */
    data class Alarm(
        /** "" = the phone's default alarm sound. */
        val soundUri: String = "",
        /** true = ring at the phone's alarm volume and ignore [volume]. */
        val useSystemVolume: Boolean = false,
        /** 1..100, mapped to loudness by AlarmSound.gain. */
        val volume: Int = 100,
        val vibrate: Boolean = true,
        /** 0 = ring until stopped. */
        val autoStopMin: Int = 10,
    ) : RuleAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "alarm")
            .put("soundUri", soundUri)
            .put("useSystemVolume", useSystemVolume)
            .put("volume", volume)
            .put("vibrate", vibrate)
            .put("autoStopMin", autoStopMin)
    }

    /** {rule} {app} {package} {title} {text} {time} are filled in URL, headers and body. */
    data class Webhook(
        val url: String = "",
        val method: String = "POST",
        /** One "Name: value" per line. */
        val headers: String = "",
        val body: String = DEFAULT_BODY,
    ) : RuleAction() {
        override fun toJson(): JSONObject = JSONObject()
            .put("type", "webhook")
            .put("url", url)
            .put("method", method)
            .put("headers", headers)
            .put("body", body)

        companion object {
            const val DEFAULT_BODY =
                "{\"rule\": \"{rule}\", \"app\": \"{app}\", \"title\": \"{title}\", \"text\": \"{text}\", \"time\": \"{time}\"}"
        }
    }

    companion object {
        fun fromJson(o: JSONObject?): RuleAction? = when (o?.optString("type")) {
            "alarm" -> Alarm(
                soundUri = o.optString("soundUri"),
                // up to 0.1.2 there was only "maxVolume": on = full volume, off = the phone's volume
                useSystemVolume = o.optBoolean("useSystemVolume", !o.optBoolean("maxVolume", true)),
                volume = o.optInt("volume", 100).coerceIn(1, 100),
                vibrate = o.optBoolean("vibrate", true),
                autoStopMin = o.optInt("autoStopMin", 10),
            )
            "webhook" -> Webhook(
                url = o.optString("url"),
                method = o.optString("method", "POST"),
                headers = o.optString("headers"),
                body = o.optString("body", Webhook.DEFAULT_BODY),
            )
            // a type from a newer version, or "autoai" from an old one: drop it rather than fail
            // the whole rule (AutoAiLeftovers reports the old ones)
            else -> null
        }
    }
}

data class Settings(
    val keepAlive: Boolean = false,
    val logNotifications: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("keepAlive", keepAlive)
        .put("logNotifications", logNotifications)

    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) Settings() else Settings(
            keepAlive = o.optBoolean("keepAlive", false),
            logNotifications = o.optBoolean("logNotifications", true),
        )
    }
}

data class Config(val rules: List<Rule> = emptyList(), val settings: Settings = Settings()) {
    /** config.json and an export are the same thing. */
    fun toJson(): JSONObject = JSONObject()
        .put("format", FORMAT)
        .put("rules", JSONArray(rules.map { it.toJson() }))
        .put("settings", settings.toJson())

    companion object {
        /**
         * The format of config.json and exports that this version writes, and the newest it knows.
         * It goes up with anything new that an older version would drop or misread (a field, an action
         * type, an enum value): such a version then leaves the file as it is and says so ([isNewer]).
         */
        const val FORMAT = 1

        /**
         * Whether [o] says it is from a newer version. No "format" is 1. What does not read as a
         * number up to [FORMAT] counts as newer: better a file left alone than one cut down.
         * [fromJson] does not ask; it reads what it knows. Whoever writes afterwards has to.
         */
        fun isNewer(o: JSONObject): Boolean {
            if (o.isNull("format")) return false
            val format = o.opt("format")?.toString()?.toDoubleOrNull()
            return format == null || !(format <= FORMAT)
        }

        fun fromJson(o: JSONObject): Config {
            val rules = o.optJSONArray("rules")
                ?: throw IllegalArgumentException("not a WakeOnNoti settings file (no rules)")
            return Config(
                rules = (0 until rules.length()).mapNotNull { rules.optJSONObject(it)?.let(Rule::fromJson) },
                settings = Settings.fromJson(o.optJSONObject("settings")),
            )
        }
    }
}

private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
    enumValues<E>().firstOrNull { it.name == name } ?: fallback
