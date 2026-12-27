package io.keepalive.android

import android.Manifest
import android.app.Application
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.UserManager
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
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
import java.util.concurrent.TimeUnit

private const val SMS_ALERT_SENDER_KT = "io.keepalive.android.SmsAlertSenderKt"

/**
 * Pins the contract of [ProductionAlertCheckDeps.dispatchFinalAlert] when
 * Android refuses to start [AlertService].
 *
 * API 31+ throws `ForegroundServiceStartNotAllowedException` from
 * `startForegroundService` when the app holds no exemption, which a final
 * alarm doesn't have if exact alarms aren't allowed. The alert must then be
 * sent without the service, see [AlertFromAlarm], and if that fails it has to
 * be tried again. `last_alarm_stage = "alert_sent"` keeps a reboot from
 * replaying the alert or re-arming monitoring (issue #181), so leaving it
 * there when nobody was contacted gives up on the alert for good.
 *
 * Setup: wrap the Robolectric Application with a Context that fails the
 * service starts the way the OS does, then drive dispatchFinalAlert.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34, 35, 36])  // matrix matches other tests; some cases override to 23
class DispatchFinalAlertTest {

    private val realCtx: Context = ApplicationProvider.getApplicationContext()

    /**
     * [foreground] stands in for what the OS does with startForegroundService:
     * return the component when the service was started, return null (an app the
     * user restricted) or throw.
     */
    private class FakeServiceStarts(
        base: Context,
        private val foreground: () -> ComponentName?
    ) : ContextWrapper(base) {
        val foregroundStarts = mutableListOf<Intent>()
        val backgroundStarts = mutableListOf<Intent>()

        override fun startForegroundService(service: Intent): ComponentName? {
            foregroundStarts.add(service)
            return foreground()
        }

        override fun startService(service: Intent): ComponentName {
            backgroundStarts.add(service)
            return ComponentName(this, AlertService::class.java)
        }
    }

    private val started = { ComponentName(realCtx, AlertService::class.java) }

    // Mimics ForegroundServiceStartNotAllowedException without needing API 31.
    private val refused = { throw IllegalStateException("Test injection: start not allowed") }

    private val smsManager = mockk<SmsManager>(relaxed = true) {
        every { divideMessage(any()) } answers { arrayListOf(firstArg<String>()) }
    }

    private val devPrefs: SharedPreferences get() = getDeviceProtectedPreferences(realCtx)
    private val prefs: SharedPreferences get() = getAppSharedPreferences(realCtx)

    @Before fun setUp() {
        // Clean slate for both stores.
        prefs.edit().clear().commit()
        devPrefs.edit().clear().commit()
        devPrefs.edit().putString("last_alarm_stage", "final").commit()

        prefs.edit().putString("PHONE_NUMBER_SETTINGS",
            """[{"phoneNumber":"+15550100","alertMessage":"help","isEnabled":true,"includeLocation":false}]"""
        ).commit()
        mockkStatic(SMS_ALERT_SENDER_KT)
        every { getSMSManager(any()) } returns smsManager
    }

    @After fun tearDown() {
        unmockkStatic(SMS_ALERT_SENDER_KT)
        unmockkConstructor(LocationHelper::class)
        backgroundLocationLimitMs = 35_000L
        AlertNetworkJob.startTimeoutMs = 10_000L
        AlertFromAlarm.running = null
        prefs.edit().clear().commit()
        devPrefs.edit().clear().commit()
    }

    private fun dispatch(
        foreground: () -> ComponentName?,
        now: Long = System.currentTimeMillis()
    ): FakeServiceStarts {
        val ctx = FakeServiceStarts(realCtx, foreground)
        ProductionAlertCheckDeps(ctx).dispatchFinalAlert(
            prefs = prefs,
            nowTimestamp = now,
            checkPeriodHours = 12f,
            restPeriods = mutableListOf()
        )

        // an alert without the service is sent on another thread
        AlertFromAlarm.running?.await(10, TimeUnit.SECONDS)
        return ctx
    }

    private fun failToSend() {
        every { getSMSManager(any()) } throws
                IllegalStateException("Test injection: nothing could be sent")
    }

    private fun verifyTextsSent(times: Int) =
        verify(exactly = times) { smsManager.sendTextMessage("+15550100", null, "help", any(), null) }

    private fun savedStage() = devPrefs.getString("last_alarm_stage", null)

    @Test fun `the service sends the alert when it is allowed to start`() {
        val ctx = dispatch(foreground = started)

        assertEquals(1, ctx.foregroundStarts.size)
        verifyTextsSent(0)
        // "alert_sent" (not "periodic") so the BootBroadcastReceiver stays
        // disarmed after a reboot when Auto-Restart is off (issue #181).
        assertEquals("alert_sent", savedStage())
    }

    @Test fun `the alert is sent without the service when Android refuses to start it`() {
        val ctx = dispatch(foreground = refused)

        verifyTextsSent(1)
        // an idle app can't start a background service either
        assertEquals(0, ctx.backgroundStarts.size)
        assertTrue(prefs.getLong("LastAlertAt", 0L) > 0L)
        assertEquals("alert_sent", savedStage())
    }

    @Test fun `the alert is sent without the service when Android ignores the start`() {
        // an app with restricted battery use gets null instead of an exception
        dispatch(foreground = { null })

        verifyTextsSent(1)
        assertEquals("alert_sent", savedStage())
    }

    @Test fun `without the service Telecom places the call`() {
        // Android blocks the usual way to call from the background, without an error
        shadowOf(realCtx as Application).grantPermissions(Manifest.permission.CALL_PHONE)
        prefs.edit().putString("contact_phone", "+15550101").commit()

        dispatch(foreground = refused)

        val telecom = realCtx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        assertEquals(Uri.parse("tel:+15550101"), shadowOf(telecom).onlyOutgoingCall.address)
    }

    @Test fun `without the service the webhook is sent from a job, in the usual format`() {
        // Doze blocks the network for the alarm, but not for the job. Robolectric doesn't run it
        AlertNetworkJob.startTimeoutMs = 100L
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse(code = 200))
        prefs.edit()
            .putBoolean("webhook_enabled", true)
            .putString("webhook_url", server.url("/hook").toString())
            .putString("webhook_method", realCtx.getString(R.string.webhook_post))
            .putString("webhook_include_location", "body_json")
            .putBoolean("webhook_location_enabled", true)
            .commit()

        dispatch(foreground = refused)

        val scheduler = realCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        assertEquals(1, scheduler.allPendingJobs.size)

        // a server that expects the location can refuse a request without these
        assertEquals(1, server.requestCount)
        val body = JSONObject(server.takeRequest().body!!.utf8())
        assertEquals(0.0, body.getDouble("lat"), 0.0)
        assertEquals(0.0, body.getDouble("lon"), 0.0)
        assertEquals(locationUnknown, body.getString("loc_message"))
        server.close()
    }

    private val locationUnknown = realCtx.getString(R.string.location_invalid_message)

    // [found] is what the lookup has when the time is up, it never finishes
    private fun dispatchWithEndlessLocationLookup(found: String) {
        backgroundLocationLimitMs = 100L
        prefs.edit().putBoolean("location_enabled", true).putString("PHONE_NUMBER_SETTINGS",
            """[{"phoneNumber":"+15550100","alertMessage":"help","isEnabled":true,"includeLocation":true}]"""
        ).commit()
        mockkConstructor(LocationHelper::class)
        every { anyConstructed<LocationHelper>().getLocationAndExecute(any()) } returns Unit
        every { anyConstructed<LocationHelper>().locationResult } returns
                LocationResult(1.0, 2.0, 3f, "", found)

        dispatch(foreground = refused)
    }

    private fun verifyLocationTextSent(text: String) =
        verify(exactly = 1) { smsManager.sendTextMessage("+15550100", null, text, any(), null) }

    @Test fun `without the service the coordinates are sent when the address takes too long`() {
        dispatchWithEndlessLocationLookup(found = "GPS coordinates are (1, 2)")

        verifyLocationTextSent("GPS coordinates are (1, 2)")
    }

    @Test fun `without the service the contacts are told when the location takes too long`() {
        dispatchWithEndlessLocationLookup(found = "")

        verifyLocationTextSent(locationUnknown)
    }

    @Test fun `an alert that could not be sent is tried again, not recorded as sent`() {
        val now = System.currentTimeMillis()
        failToSend()

        dispatch(foreground = refused, now = now)

        assertRetryScheduled(now)
    }

    @Test fun `unlocking the phone still counts as the answer while an alert is tried again`() {
        // doAlertCheck clears the flag before it sends the alert. BOOT_COMPLETED needs it
        // to know that the unlock is the answer
        devPrefs.edit().putBoolean("direct_boot_notification_pending", false).commit()
        val userManager = shadowOf(realCtx.getSystemService(Context.USER_SERVICE) as UserManager)
        failToSend()

        dispatch(foreground = refused)
        assertFalse(devPrefs.getBoolean("direct_boot_notification_pending", false))

        userManager.setUserUnlocked(false)
        dispatch(foreground = refused)
        assertTrue(devPrefs.getBoolean("direct_boot_notification_pending", false))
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
        val ctx = dispatch(foreground = refused)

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

        dispatch(foreground = refused, now = before)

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
        failToSend()

        dispatch(foreground = refused, now = now)

        assertRetryScheduled(now)
    }

    @Test fun `auto_restart_monitoring disabled means no reschedule after dispatch`() {
        // auto_restart_monitoring defaults to false; do not set it.
        dispatch(foreground = started)

        assertEquals("with auto_restart_monitoring=false, NextAlarmTimestamp " +
                "should NOT be written by dispatchFinalAlert",
            0L, prefs.getLong("NextAlarmTimestamp", 0L))
    }
}
