package io.github.niklasvelo.wakeonnoti.engine

import android.app.Notification
import android.app.Person
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.annotation.RequiresApi
import io.github.niklasvelo.wakeonnoti.system.Apps

/** The parts of a notification rules look at, flattened to plain text. */
data class NotiEvent(
    val pkg: String,
    val appName: String,
    val title: String,
    val text: String,
    val key: String = "",
    /**
     * Newest message time for chats (MessagingStyle), so the same words sent twice are two
     * events. Not the notification's `when`: many apps refresh that on every in-place update.
     */
    val stamp: Long = 0,
    val ongoing: Boolean = false,
    /** Shown by a running foreground service. Not always [ongoing]: Android 15 leaves that flag off
     *  unless the app calls setOngoing, so a music player can be this and not that. */
    val foregroundService: Boolean = false,
    /** Whom the app says it is about: the caller, a chat's newest sender, its listed people. */
    val people: List<NotiPerson> = emptyList(),
    /** Notification.CallStyle's type (Android 12+): 1 incoming, 2 ongoing, 3 screening; 0 = none given. */
    val callType: Int = 0,
    /** Notification.category: "call" for a call in progress (ringing, answered, dialing), "missed_call", ... */
    val category: String = "",
    val channel: String = "",
    /** Has a full-screen intent: what a ringing call uses to come up over the lock screen. */
    val fullScreen: Boolean = false,
    /** Has CallStyle's answer button (android.answerIntent): a call that can still be answered. */
    val answerable: Boolean = false,
    /** Shows a running timer (android.showChronometer), as an answered call does. */
    val chronometer: Boolean = false,
    val groupSummary: Boolean = false,
    /**
     * AudioManager's mode when the notification came: MODE_IN_CALL (2) / MODE_IN_COMMUNICATION (3)
     * once a call is answered or being dialled; a ringing call leaves it at MODE_RINGTONE (1), or at
     * MODE_NORMAL (0) when the ringer is silent. -1 = not read. Needs no permission.
     */
    val audioMode: Int = -1,
    /** When it came, or was posted, by the wall clock: what is shown and sent, and compared with post times. */
    val time: Long = System.currentTimeMillis(),
    /**
     * The same moment on the clock since boot (SystemClock.elapsedRealtime), which nobody can set:
     * what a cooldown and [Dedupe]'s window are measured by. Setting the phone's clock back would
     * otherwise hold both until it had caught up. Means nothing after a reboot ([CatchUp] sees to
     * the cooldown there). Where it is not given (tests) it runs along with [time].
     */
    val elapsed: Long = time,
) {
    /**
     * This event, read just now, as one posted at [posted]: what a reconnect finds showing. [time]
     * is the post time, and [elapsed] lies as far back as that was when it was read. Android gives
     * the post time by the wall clock only, so a clock set since the post changes that age; a post
     * time ahead of the clock counts as just posted ([CatchUp.plan] drops one far ahead).
     */
    fun postedAt(posted: Long) = copy(time = posted, elapsed = elapsed - (time - posted).coerceAtLeast(0))

    val fingerprint get() = listOf(pkg, title, text, stamp.toString()).joinToString("\u0001")

    /** A call in progress, ringing or not: the phone app's (or WhatsApp's) call notification. */
    val isCall get() = category == CATEGORY_CALL || callType != 0

    val isMissedCall get() = category == CATEGORY_MISSED_CALL

    /**
     * The key under which the log holds one entry for all updates of this notification ([LogMerge]), or
     * "": an entry of its own. A notification that stays ([ongoing], or a foreground service's, as a
     * music player's is) gets its key; its updates are the same thing changing. Never a call: its
     * entries say, post by post, what it carried and what each rule made of it, ringing then answered
     * under the same key. Not a notification that comes and goes (a chat, a mail), however quick: each
     * post of it can be a new message, and its entry is how one tells that Android delivered it.
     */
    val logKey get() = if ((ongoing || foregroundService) && !isCall && !isMissedCall) key else ""

    /** The phone is in a call already (answered, or dialling out), by [audioMode]. */
    val inCall get() = audioMode == MODE_IN_CALL || audioMode == MODE_IN_COMMUNICATION

    /**
     * Someone is calling this phone. Ringing, whatever else: CallStyle "incoming" or "screening",
     * an answer button, or a full-screen intent (what a ringing call uses to come up over the lock
     * screen). Not ringing: the phone already in a call, a running timer, or, without CallStyle, a
     * channel for ongoing calls. CallStyle "ongoing" with none of that is ringing.
     *
     * Google's Phone (emulator, API 35): ringing is "incoming" with an answer button and a
     * full-screen intent on phone_incoming_call; answered is the same notification turned "ongoing"
     * with a timer; calling out first posts no CallStyle on phone_ongoing_call, then "ongoing" - the
     * audio mode is MODE_IN_CALL from the first second of dialling. Samsung is said to post even a
     * ringing call as "ongoing": that is what the audio mode tells apart, as before the call is
     * answered the phone is not in a call, ringer silent or not.
     */
    val ringing: Boolean get() = isCall && when {
        callType == CALL_INCOMING || callType == CALL_SCREENING || answerable || fullScreen -> true
        inCall || chronometer -> false
        callType == CALL_ONGOING -> true
        else -> !ONGOING_CHANNEL.containsMatchIn(channel)
    }

    /** A call that is answered, or one this phone is making: not the caller calling. */
    val callConnected get() = isCall && !ringing

    /**
     * What a call notification says about itself, for the log: the one place that shows what a
     * phone (Samsung's in-call app, WhatsApp, ...) really sends, and so why a rule did not fire.
     */
    fun callDetails(): String {
        val state = when {
            !isCall -> if (isMissedCall) "missed call" else "not a call"
            callConnected -> "answered or outgoing"
            else -> "ringing"
        }
        val style = when (callType) {
            0 -> "no CallStyle"
            CALL_INCOMING -> "CallStyle incoming"
            CALL_ONGOING -> "CallStyle ongoing"
            CALL_SCREENING -> "CallStyle screening"
            else -> "CallStyle $callType"
        }
        val signals = listOfNotNull(
            "Call: $state", style,
            "answer button".takeIf { answerable }, "full-screen".takeIf { fullScreen }, "timer".takeIf { chronometer },
            "ongoing".takeIf { ongoing }, "foreground service".takeIf { foregroundService },
            "group summary".takeIf { groupSummary },
            "category ${category.ifEmpty { "none" }}", "channel ${channel.ifEmpty { "none" }}",
            when (audioMode) {
                -1 -> null
                MODE_IN_CALL, MODE_IN_COMMUNICATION -> "phone in a call"
                MODE_RINGTONE -> "phone ringing"
                else -> "phone not in a call (audio mode $audioMode)"
            },
        )
        val persons = people.map { p ->
            val uri = when {
                p.uri.isEmpty() -> null
                ContactMatch.lookupKeyOf(p.uri) != null -> "contact link"
                else -> p.uri
            }
            listOfNotNull(p.name.ifEmpty { null }, uri?.let { "($it)" }).joinToString(" ")
        }
        return signals.joinToString(" · ") + "\nPeople: " + persons.ifEmpty { listOf("none") }.joinToString("; ")
    }

    companion object {
        fun from(context: Context, sbn: StatusBarNotification): NotiEvent {
            val n = sbn.notification
            val ex = n.extras
            fun cs(key: String) = ex.getCharSequence(key)?.toString()?.trim().orEmpty()

            // MessagingStyle (WhatsApp, Signal, Telegram, SMS): the newest message is
            // what just arrived. Older lines stay out on purpose - otherwise a keyword
            // in an old message re-fires the rule on every new, unrelated message.
            @Suppress("DEPRECATION")
            val messages = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
            val newest = messages?.lastOrNull() as? Bundle
            val title = titleOf(
                conversation = if (Build.VERSION.SDK_INT >= 28) cs(Notification.EXTRA_CONVERSATION_TITLE) else "",
                title = cs(Notification.EXTRA_TITLE),
                bigTitle = cs(Notification.EXTRA_TITLE_BIG),
                sender = newest?.let { sender(it) },
            )
            val text = textOf(
                message = newest?.getCharSequence("text"),
                extras = listOf(
                    cs(Notification.EXTRA_TEXT),
                    cs(Notification.EXTRA_BIG_TEXT),
                    cs(Notification.EXTRA_SUB_TEXT),
                    cs(Notification.EXTRA_SUMMARY_TEXT),
                    cs(Notification.EXTRA_INFO_TEXT),
                ),
                lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES),
                ticker = n.tickerText,
            )
            val stamp = newest?.getLong("time")?.takeIf { it > 0 } ?: 0L
            val callType = if (Build.VERSION.SDK_INT >= 31) runCatching { ex.getInt(EXTRA_CALL_TYPE, 0) }.getOrDefault(0) else 0

            return NotiEvent(
                pkg = sbn.packageName,
                appName = Apps.label(context, sbn.packageName),
                title = title,
                text = text,
                key = sbn.key,
                stamp = stamp,
                ongoing = sbn.isOngoing,
                foregroundService = n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
                // never worth losing the notification over: an app may put anything under these keys
                people = runCatching { people(ex, newest) }.getOrDefault(emptyList()),
                callType = callType,
                category = n.category.orEmpty(),
                channel = n.channelId.orEmpty(),
                fullScreen = n.fullScreenIntent != null,
                answerable = ex.containsKey(EXTRA_ANSWER_INTENT),
                chronometer = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false),
                groupSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                // only a call asks: is the phone in one already (ringing or not)
                audioMode = if (n.category == Notification.CATEGORY_CALL || callType != 0) {
                    runCatching { context.getSystemService(AudioManager::class.java)?.mode }.getOrNull() ?: -1
                } else -1,
                elapsed = SystemClock.elapsedRealtime(),
            )
        }

        fun sample(context: Context, pkg: String?, keyword: String?, title: String? = null) = NotiEvent(
            pkg = pkg ?: context.packageName,
            appName = Apps.label(context, pkg ?: context.packageName),
            title = title?.takeIf { it.isNotBlank() } ?: "Test notification",
            text = keyword?.takeIf { it.isNotBlank() } ?: "This is a test",
            key = "test",
        )

        // Notification.EXTRA_CALL_PERSON / EXTRA_CALL_TYPE / EXTRA_ANSWER_INTENT, public only from API 31 / 33
        private const val EXTRA_CALL_PERSON = "android.callPerson"
        private const val EXTRA_CALL_TYPE = "android.callType"
        private const val EXTRA_ANSWER_INTENT = "android.answerIntent"

        /** A channel for calls already going on: Google's phone_ongoing_call, AOSP's too. */
        private val ONGOING_CHANNEL = Regex("ongoing|outgoing", RegexOption.IGNORE_CASE)

        /** AudioManager.MODE_RINGTONE / MODE_IN_CALL / MODE_IN_COMMUNICATION. */
        const val MODE_RINGTONE = 1
        const val MODE_IN_CALL = 2
        const val MODE_IN_COMMUNICATION = 3

        const val CATEGORY_CALL = "call"
        const val CATEGORY_MISSED_CALL = "missed_call"

        /** Notification.CallStyle.CALL_TYPE_INCOMING / _ONGOING / _SCREENING. */
        const val CALL_INCOMING = 1
        const val CALL_ONGOING = 2
        const val CALL_SCREENING = 3

        /**
         * A chat's people are everyone in it, so there only the newest message's sender counts -
         * the same reason older lines stay out of the text. Elsewhere (calls) the listed people
         * are the ones it is about.
         */
        @Suppress("DEPRECATION")
        private fun people(ex: Bundle, newest: Bundle?): List<NotiPerson> {
            val out = mutableListOf<NotiPerson>()
            if (newest != null) {
                if (Build.VERSION.SDK_INT >= 28) newest.getParcelable<Person>("sender_person")?.let { out += it.toNoti() }
            } else {
                if (Build.VERSION.SDK_INT >= 28) {
                    ex.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST)?.forEach { out += it.toNoti() }
                }
                ex.getStringArray(Notification.EXTRA_PEOPLE)?.forEach { out += NotiPerson(uri = it.orEmpty()) }
            }
            if (Build.VERSION.SDK_INT >= 31) ex.getParcelable<Person>(EXTRA_CALL_PERSON)?.let { out += it.toNoti() }
            return out.filter { it.name.isNotBlank() || it.uri.isNotBlank() }.distinct()
        }

        @RequiresApi(28)
        private fun Person.toNoti() = NotiPerson(name?.toString()?.trim().orEmpty(), uri.orEmpty())

        private fun sender(m: Bundle): String? {
            m.getCharSequence("sender")?.let { return it.toString() }
            if (Build.VERSION.SDK_INT >= 28) {
                @Suppress("DEPRECATION")
                m.getParcelable<Person>("sender_person")?.name?.let { return it.toString() }
            }
            return null
        }

        /**
         * The title, from what [from] reads off a notification (trimmed there, but for [sender]):
         * a chat's name, the title, its long form, a chat's newest sender.
         */
        internal fun titleOf(conversation: String, title: String, bigTitle: String, sender: String?): String =
            join(listOfNotNull(conversation, title, bigTitle, sender), " · ")

        /**
         * The text, likewise: a chat's newest [message] first, then [extras] (text, big text, sub
         * text, summary, info; trimmed already), then the last of an inbox's [lines]. The [ticker]
         * counts only when all of that says nothing.
         */
        internal fun textOf(
            message: CharSequence?,
            extras: List<String>,
            lines: Array<out CharSequence?>?,
            ticker: CharSequence?,
        ): String {
            val texts = mutableListOf<String>()
            message?.let { texts += it.toString().trim() }
            texts += extras
            lines?.lastOrNull()?.let { texts += it.toString().trim() }
            if (texts.all { it.isEmpty() }) ticker?.let { texts += it.toString().trim() }
            return join(texts, "\n")
        }

        /**
         * Drops blanks, repeats, and parts that stand in a longer part as whole words (BIG_TEXT
         * usually repeats TEXT). Letters inside a longer word are no repeat: the sender "Anna" in
         * the group "Annabell's party" is somebody the title would otherwise not name.
         */
        private fun join(parts: List<String>, separator: String): String {
            val clean = parts.filter { it.isNotEmpty() }.distinct()
            return clean.filter { p -> clean.none { o -> o != p && holds(o, p) } }.joinToString(separator)
        }

        /** [part] stands in [longer] with no letter, digit or "_" (or a letter's mark) right before or after it. */
        private fun holds(longer: String, part: String): Boolean =
            part in longer && Regex("(?<!$WORD)" + Regex.escape(part) + "(?!$WORD)").containsMatchIn(longer)

        private const val WORD = "[\\p{L}\\p{M}\\p{N}_]"
    }
}
