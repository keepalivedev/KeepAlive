package io.keepalive.android

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins the contract of [ProductionAlertCheckDeps.dispatchFinalAlert] when
 * Android refuses to start [AlertService].
 *
 * API 31+ throws `ForegroundServiceStartNotAllowedException` from
 * `startForegroundService` when the app holds no exemption, which a final
 * alarm doesn't have if exact alarms aren't allowed. The alert must then go
 * out from a background service instead, and if that can't be started either
 * it has to be tried again. Only a started service may be recorded as
 * `last_alarm_stage = "alert_sent"`: that marker keeps a reboot from replaying
 * the alert or re-arming monitoring (issue #181), so writing it when nobody
 * was contacted gives up on the alert for good.
 *
 * Setup: wrap the Robolectric Application with a Context that fails the
 * service starts the way the OS does, then drive dispatchFinalAlert.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34, 35, 36])  // matrix matches other tests; some cases override to 23
class DispatchFinalAlertTest {

    private val realCtx: Context = ApplicationProvider.getApplicationContext()

    /**
     * [foreground] and [background] stand in for what the OS does with
     * startForegroundService and startService: return the component when the
     * service was started, return null (an app the user restricted) or throw.
     */
    private class FakeServiceStarts(
        base: Context,
        private val foreground: () -> ComponentName?,
        private val background: () -> ComponentName?
    ) : ContextWrapper(base) {
        val foregroundStarts = mutableListOf<Intent>()
        val backgroundStarts = mutableListOf<Intent>()

        override fun startForegroundService(service: Intent): ComponentName? {
            foregroundStarts.add(service)
            return foreground()
        }

        override fun startService(service: Intent): ComponentName? {
            backgroundStarts.add(service)
            return background()
        }
    }

    private val started = { ComponentName(realCtx, AlertService::class.java) }

    // Mimics ForegroundServiceStartNotAllowedException and
    // BackgroundServiceStartNotAllowedException without needing API 31.
    private val refused = { throw IllegalStateException("Test injection: start not allowed") }

    private val devPrefs: SharedPreferences get() = getDeviceProtectedPreferences(realCtx)
    private val prefs: SharedPreferences get() = getAppSharedPreferences(realCtx)

    @Before fun setUp() {
        // Clean slate for both stores.
        prefs.edit().clear().commit()
        devPrefs.edit().clear().commit()
        devPrefs.edit().putString("last_alarm_stage", "final").commit()
    }

    @After fun tearDown() {
        prefs.edit().clear().commit()
        devPrefs.edit().clear().commit()
    }

    private fun dispatch(
        foreground: () -> ComponentName?,
        background: () -> ComponentName?,
        now: Long = System.currentTimeMillis()
    ): FakeServiceStarts {
        val ctx = FakeServiceStarts(realCtx, foreground, background)
        ProductionAlertCheckDeps(ctx).dispatchFinalAlert(
            prefs = prefs,
            nowTimestamp = now,
            checkPeriodHours = 12f,
            restPeriods = mutableListOf()
        )
        return ctx
    }

    private fun savedStage() = devPrefs.getString("last_alarm_stage", null)

    @Test fun `a foreground start is all it takes when it is allowed`() {
        val ctx = dispatch(foreground = started, background = refused)

        assertEquals(1, ctx.foregroundStarts.size)
        assertEquals("the alert must not be sent twice", 0, ctx.backgroundStarts.size)
        // "alert_sent" (not "periodic") so the BootBroadcastReceiver stays
        // disarmed after a reboot when Auto-Restart is off (issue #181).
        assertEquals("alert_sent", savedStage())
    }

    @Test fun `the alert is sent from the background when a foreground start is refused`() {
        val ctx = dispatch(foreground = refused, background = started)

        assertEquals(1, ctx.backgroundStarts.size)
        // the same trigger time, so AlertService would recognise a duplicate
        assertEquals(
            ctx.foregroundStarts.single().getLongExtra(AlertService.EXTRA_ALERT_TRIGGER_TIMESTAMP, 0L),
            ctx.backgroundStarts.single().getLongExtra(AlertService.EXTRA_ALERT_TRIGGER_TIMESTAMP, -1L)
        )
        assertEquals("alert_sent", savedStage())
    }

    @Test fun `an alert that could not be started is tried again, not recorded as sent`() {
        val now = System.currentTimeMillis()

        dispatch(foreground = refused, background = refused, now = now)

        assertRetryScheduled(now)
    }

    @Test fun `unlocking the phone still answers the prompt while an alert is tried again`() {
        // doAlertCheck clears the flag before it sends the alert. BOOT_COMPLETED needs it
        // to know that the unlock answers a prompt that is still up
        devPrefs.edit().putBoolean("direct_boot_notification_pending", false).commit()
        val userManager = shadowOf(realCtx.getSystemService(Context.USER_SERVICE) as UserManager)

        dispatch(foreground = refused, background = refused)
        assertFalse(devPrefs.getBoolean("direct_boot_notification_pending", false))

        userManager.setUserUnlocked(false)
        dispatch(foreground = refused, background = refused)
        assertTrue(devPrefs.getBoolean("direct_boot_notification_pending", false))
    }

    @Test fun `a start that Android ignores is tried again too`() {
        // an app with restricted battery use gets null instead of an exception
        val now = System.currentTimeMillis()

        dispatch(foreground = { null }, background = { null }, now = now)

        assertRetryScheduled(now)
    }

    private fun assertRetryScheduled(now: Long) {
        assertEquals("final", savedStage())
        val retryAt = devPrefs.getLong("NextAlarmTimestamp", 0L)
        assertTrue("the next try must be minutes away, got ${retryAt - now} ms",
            retryAt in (now + 60_000L)..(now + 10 * 60_000L))
    }

    @Test
    @Config(sdk = [23])
    fun `last_alarm_stage becomes alert_sent below API N`() {
        // The write used to be gated on API N, so below N the marker was never
        // recorded and every reader fell back to the "periodic" default. That let
        // MonitoringWatchdogWorker re-arm monitoring after an alert had already
        // been sent with Auto-Restart off - the false alerts from issue #181.
        val ctx = dispatch(foreground = refused, background = started)

        assertEquals("startForegroundService doesn't exist before API 26",
            0, ctx.foregroundStarts.size)
        assertEquals(1, ctx.backgroundStarts.size)
        assertEquals("alert_sent", savedStage())
    }

    @Test fun `auto_restart_monitoring re-schedules after the alert`() {
        // We can't easily observe AlarmManager.set from this layer (it's mocked
        // by Robolectric), but we CAN observe that the credential-store
        // `NextAlarmTimestamp` gets a value populated by setAlarm.
        prefs.edit().putBoolean("auto_restart_monitoring", true).commit()
        val before = System.currentTimeMillis()

        dispatch(foreground = refused, background = started, now = before)

        val saved = prefs.getLong("NextAlarmTimestamp", 0)
        assertTrue("NextAlarmTimestamp must be populated by the auto-restart, got $saved",
            saved >= before + 11 * 60 * 60_000L)

        // the auto-restart scheduleAlarm runs after the "alert_sent" write and
        // must overwrite it — the new periodic cycle is what a reboot should
        // restore, not the disarmed post-alert state
        assertEquals("periodic", savedStage())
    }

    @Test fun `auto_restart_monitoring does not replace the retry of a failed alert`() {
        prefs.edit().putBoolean("auto_restart_monitoring", true).commit()
        val now = System.currentTimeMillis()

        dispatch(foreground = refused, background = refused, now = now)

        assertRetryScheduled(now)
    }

    @Test fun `auto_restart_monitoring disabled means no reschedule after dispatch`() {
        // auto_restart_monitoring defaults to false; do not set it.
        dispatch(foreground = started, background = refused)

        assertEquals("with auto_restart_monitoring=false, NextAlarmTimestamp " +
                "should NOT be written by dispatchFinalAlert",
            0L, prefs.getLong("NextAlarmTimestamp", 0L))
    }
}
