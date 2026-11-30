package io.github.niklasvelo.wakeonnoti.engine

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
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
    val time: Long = System.currentTimeMillis(),
) {
    val fingerprint get() = listOf(pkg, title, text, stamp.toString()).joinToString("\u0001")

    companion object {
        fun from(context: Context, sbn: StatusBarNotification): NotiEvent {
            val n = sbn.notification
            val ex = n.extras
            fun cs(key: String) = ex.getCharSequence(key)?.toString()?.trim().orEmpty()

            var stamp = 0L
            val titles = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 28) titles += cs(Notification.EXTRA_CONVERSATION_TITLE)
            titles += cs(Notification.EXTRA_TITLE)
            titles += cs(Notification.EXTRA_TITLE_BIG)
            val texts = mutableListOf(
                cs(Notification.EXTRA_TEXT),
                cs(Notification.EXTRA_BIG_TEXT),
                cs(Notification.EXTRA_SUB_TEXT),
                cs(Notification.EXTRA_SUMMARY_TEXT),
                cs(Notification.EXTRA_INFO_TEXT),
            )

            // MessagingStyle (WhatsApp, Signal, Telegram, SMS): the newest message is
            // what just arrived. Older lines stay out on purpose - otherwise a keyword
            // in an old message re-fires the rule on every new, unrelated message.
            @Suppress("DEPRECATION")
            val messages = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
            val newest = messages?.lastOrNull() as? Bundle
            newest?.let { m ->
                m.getCharSequence("text")?.toString()?.trim()?.let { texts.add(0, it) }
                sender(m)?.let { titles += it }
                m.getLong("time").takeIf { it > 0 }?.let { stamp = it }
            }
            ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()?.let { texts += it.toString().trim() }
            if (texts.all { it.isEmpty() }) n.tickerText?.let { texts += it.toString().trim() }

            return NotiEvent(
                pkg = sbn.packageName,
                appName = Apps.label(context, sbn.packageName),
                title = join(titles, " · "),
                text = join(texts, "\n"),
                key = sbn.key,
                stamp = stamp,
                ongoing = sbn.isOngoing,
                foregroundService = n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
                // never worth losing the notification over: an app may put anything under these keys
                people = runCatching { people(ex, newest) }.getOrDefault(emptyList()),
                callType = if (Build.VERSION.SDK_INT >= 31) runCatching { ex.getInt(EXTRA_CALL_TYPE, 0) }.getOrDefault(0) else 0,
            )
        }

        fun sample(context: Context, pkg: String?, keyword: String?, title: String? = null) = NotiEvent(
            pkg = pkg ?: context.packageName,
            appName = Apps.label(context, pkg ?: context.packageName),
            title = title?.takeIf { it.isNotBlank() } ?: "Test notification",
            text = keyword?.takeIf { it.isNotBlank() } ?: "This is a test",
            key = "test",
        )

        // Notification.EXTRA_CALL_PERSON / EXTRA_CALL_TYPE, public only from API 31 / 33
        private const val EXTRA_CALL_PERSON = "android.callPerson"
        private const val EXTRA_CALL_TYPE = "android.callType"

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

        /** Drops blanks, repeats, and parts contained in a longer part (BIG_TEXT usually repeats TEXT). */
        private fun join(parts: List<String>, separator: String): String {
            val clean = parts.filter { it.isNotEmpty() }.distinct()
            return clean.filter { p -> clean.none { o -> o != p && o.contains(p) } }.joinToString(separator)
        }
    }
}
