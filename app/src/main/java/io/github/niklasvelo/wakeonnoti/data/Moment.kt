package io.github.niklasvelo.wakeonnoti.data

import org.json.JSONArray

/**
 * A moment by both of the phone's clocks: [time] the wall clock, which anybody can set, and
 * [elapsed] the clock since boot (SystemClock.elapsedRealtime), which nobody can, counted from boot
 * number [boot] (Settings.Global.BOOT_COUNT; -1 where Android does not say).
 *
 * Whatever has to last a while is measured from one: a rule's cooldown (AutoAI task #1431), the
 * doctor's pause between repairs, the 6 hours between background update checks and the time a
 * reconnect catches up from (task #1434). By the wall clock alone, setting it back held each of them
 * until the clock had caught up again - a day set back, a day without.
 *
 * No Android in here, so tests reach it.
 */
data class Moment(val time: Long, val elapsed: Long, val boot: Int) {

    /**
     * How long before [now] this was. Within the boot it was taken in, by the clock since boot,
     * whatever the wall clock was set to since. After a reboot only the wall clock tells; it was
     * before this boot though, so at least as long ago as the phone is up: with the clock set back,
     * whatever waits on it is over that long after the boot at the latest.
     */
    fun ageAt(now: Moment): Long {
        // without a boot count, a kept time ahead of the clock since boot still tells a reboot
        if (boot == now.boot && elapsed <= now.elapsed) return now.elapsed - elapsed
        return maxOf(now.time - time, now.elapsed)
    }

    /** How it is kept: [time, elapsed, boot]. */
    fun toJson(): JSONArray = JSONArray().put(time).put(elapsed).put(boot)

    companion object {
        /**
         * A moment an older version kept by the wall clock alone. Its boot is unknown, so it counts
         * as one before this boot ([ageAt]): by the wall clock, and at least as long ago as the phone is up.
         */
        fun byWallClock(time: Long) = Moment(time, -1, NO_BOOT)

        /** What [toJson] wrote; anything else is an exception. */
        fun fromJson(a: JSONArray) = Moment(a.getLong(0), a.getLong(1), a.getInt(2))

        /** What [toJson] wrote, as text; null for nothing, or for anything else. */
        fun parse(kept: String?): Moment? = kept?.let { runCatching { fromJson(JSONArray(it)) }.getOrNull() }

        /** Never a boot count Android gives, nor the -1 for none. */
        private const val NO_BOOT = Int.MIN_VALUE
    }
}
