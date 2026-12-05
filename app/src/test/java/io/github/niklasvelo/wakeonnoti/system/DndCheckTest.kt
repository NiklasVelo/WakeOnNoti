package io.github.niklasvelo.wakeonnoti.system

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_CALLS
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA
import io.github.niklasvelo.wakeonnoti.system.DndCheck.Result
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the status list says about Do Not Disturb (AutoAI task #1416). The cases that mute were
 * measured on an Android 15 emulator: total silence, and "priority only" without alarms.
 */
class DndCheckTest {
    /** Policy.priorityCategories with and without alarms, other things allowed in both. */
    private val withAlarms = PRIORITY_CATEGORY_ALARMS or PRIORITY_CATEGORY_CALLS
    private val without = PRIORITY_CATEGORY_CALLS or PRIORITY_CATEGORY_MEDIA

    private fun check(
        filter: Int = INTERRUPTION_FILTER_ALL,
        access: Boolean = true,
        active: Int? = withAlarms,
        own: Int? = withAlarms,
        sdk: Int = 35,
    ) = DndCheck.of(sdk, access, filter, active, own)

    @Test
    fun offAndSetToLetAlarmsThroughIsFine() {
        assertEquals(Result.OK, check())
    }

    @Test
    fun onInAWayThatLetsAlarmsThroughIsFine() {
        assertEquals(Result.OK, check(filter = INTERRUPTION_FILTER_PRIORITY))
        // "alarms only" lets them through whatever the priority settings say
        assertEquals(Result.OK, check(filter = INTERRUPTION_FILTER_ALARMS, active = without))
    }

    @Test
    fun totalSilenceMutesWhateverElseIsTrue() {
        assertEquals(Result.TOTAL_SILENCE, check(filter = INTERRUPTION_FILTER_NONE))
        assertEquals(Result.TOTAL_SILENCE, check(filter = INTERRUPTION_FILTER_NONE, own = without))
        assertEquals(Result.TOTAL_SILENCE, check(filter = INTERRUPTION_FILTER_NONE, access = false, active = null, own = null))
        assertEquals(Result.TOTAL_SILENCE, check(filter = INTERRUPTION_FILTER_NONE, sdk = 26, active = null, own = null))
    }

    @Test
    fun priorityOnlyWithoutAlarmsMutesNow() {
        assertEquals(Result.BLOCKING, check(filter = INTERRUPTION_FILTER_PRIORITY, active = without, own = without))
    }

    @Test
    fun whatIsInForceCountsNotTheOwnSettings() {
        // a schedule or mode that is on brings its own policy
        assertEquals(Result.BLOCKING, check(filter = INTERRUPTION_FILTER_PRIORITY, active = without, own = withAlarms))
        // and one that lets alarms through leaves the own settings as the thing to warn of
        assertEquals(Result.SET_TO_BLOCK, check(filter = INTERRUPTION_FILTER_PRIORITY, active = withAlarms, own = without))
    }

    @Test
    fun settingsThatBlockAlarmsAreWarnedOfWhileNotInForce() {
        assertEquals(Result.SET_TO_BLOCK, check(active = without, own = without))
        assertEquals(Result.SET_TO_BLOCK, check(filter = INTERRUPTION_FILTER_ALARMS, own = without))
        assertEquals(Result.SET_TO_BLOCK, check(filter = INTERRUPTION_FILTER_UNKNOWN, own = without))
    }

    @Test
    fun withoutAccessItWarnsEvenWhileDoNotDisturbIsOff() {
        assertEquals(Result.NO_ACCESS, check(access = false, own = null))
        assertEquals(Result.NO_ACCESS, check(access = false, filter = INTERRUPTION_FILTER_ALARMS, own = null))
        assertEquals(Result.NO_ACCESS, check(access = false, filter = INTERRUPTION_FILTER_PRIORITY, own = null))
        assertEquals(Result.NO_ACCESS, check(access = false, filter = INTERRUPTION_FILTER_PRIORITY, active = null, own = null))
        assertEquals(Result.NO_ACCESS, check(access = false, sdk = 26, active = null, own = null))
    }

    @Test
    fun withoutAccessABlockThatIsInForceIsStillNamed() {
        assertEquals(Result.BLOCKING, check(access = false, filter = INTERRUPTION_FILTER_PRIORITY, active = without, own = null))
    }

    @Test
    fun beforeAndroid9PriorityOnlyCannotBlockAlarms() {
        // no such category yet: its bit is never set, and means nothing
        assertEquals(Result.OK, check(filter = INTERRUPTION_FILTER_PRIORITY, active = without, own = without, sdk = 27))
        assertEquals(Result.BLOCKING, check(filter = INTERRUPTION_FILTER_PRIORITY, active = without, own = without, sdk = 28))
    }

    @Test
    fun whatCannotBeReadIsNoWarningWithAccess() {
        assertEquals(Result.OK, check(filter = INTERRUPTION_FILTER_PRIORITY, active = null, own = null))
    }
}
