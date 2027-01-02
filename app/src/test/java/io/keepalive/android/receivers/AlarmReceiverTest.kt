package io.keepalive.android.receivers

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Looper
import android.os.UserManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import io.keepalive.android.AlertFromAlarm
import io.keepalive.android.AppController
import io.keepalive.android.doAlertCheck
import io.keepalive.android.getAppSharedPreferences
import io.keepalive.android.getDeviceProtectedPreferences
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val ALERT_FUNCTIONS_KT = "io.keepalive.android.AlertFunctionsKt"

/**
 * Tests the `enabled`-preference gate in [AlarmReceiver.onReceive] and the
 * stage wiring. The deep logic of [doAlertCheck] is covered elsewhere —
 * here we mock it to confirm *whether* and *with what stage* it's called.
 */
@RunWith(RobolectricTestRunner::class)
class AlarmReceiverTest {

    private val appCtx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        mockkStatic(ALERT_FUNCTIONS_KT)
        every { doAlertCheck(any<Context>(), any()) } returns Unit
        // Default: app enabled, and the saved stage expects a final so tests that
        // deliver one are not treated as stale
        getAppSharedPreferences(appCtx).edit()
            .putBoolean("enabled", true)
            .commit()
        getDeviceProtectedPreferences(appCtx).edit()
            .putString("last_alarm_stage", "final")
            .commit()
    }

    // A delivery is only valid if the saved state still expects it. Otherwise a
    // final the watchdog re-armed can fire after the original already dispatched
    // and wrote alert_sent - a second alert - or after an acknowledgement.

    @Test fun `a final is ignored once the saved stage is no longer final`() {
        getDeviceProtectedPreferences(appCtx).edit().putString("last_alarm_stage", "periodic").commit()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "final"))

        verify(exactly = 0) { doAlertCheck(any<Context>(), any()) }
    }

    @Test fun `any delivery is ignored after alert_sent`() {
        getDeviceProtectedPreferences(appCtx).edit().putString("last_alarm_stage", "alert_sent").commit()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        verify(exactly = 0) { doAlertCheck(any<Context>(), any()) }
    }

    @Test fun `a periodic delivery is not gated on the saved stage`() {
        // setAlarm(final) replaces the same PendingIntent, so a periodic intent can
        // only arrive while a periodic (or nothing) is saved; no reason to block it.
        getDeviceProtectedPreferences(appCtx).edit().putString("last_alarm_stage", "periodic").commit()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
    }

    @After fun tearDown() {
        unmockkStatic(ALERT_FUNCTIONS_KT)
    }

    @Test fun `onReceive short-circuits when app is disabled`() {
        getAppSharedPreferences(appCtx).edit().putBoolean("enabled", false).commit()
        val intent = Intent().putExtra("AlarmStage", "periodic")

        AlarmReceiver().onReceive(appCtx, intent)

        verify(exactly = 0) { doAlertCheck(any<Context>(), any()) }
    }

    @Test fun `onReceive calls doAlertCheck with periodic stage from intent`() {
        val intent = Intent().putExtra("AlarmStage", "periodic")

        AlarmReceiver().onReceive(appCtx, intent)

        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
    }

    @Test fun `onReceive calls doAlertCheck with final stage from intent`() {
        val intent = Intent().putExtra("AlarmStage", "final")

        AlarmReceiver().onReceive(appCtx, intent)

        verify(exactly = 1) { doAlertCheck(any<Context>(), "final") }
    }

    @Test fun `onReceive with no AlarmStage extra defaults to periodic`() {
        AlarmReceiver().onReceive(appCtx, Intent())

        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
    }

    // A receiver that is over no longer keeps the phone awake or the app running, which
    // an alert that is sent without AlertService depends on

    private fun deliverBySystem(): BroadcastReceiver.PendingResult {
        val receiver = AlarmReceiver()
        val intent = Intent("test.ALARM").putExtra("AlarmStage", "final")
        appCtx.registerReceiver(receiver, IntentFilter("test.ALARM"), Context.RECEIVER_NOT_EXPORTED)
        appCtx.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
        appCtx.unregisterReceiver(receiver)

        verify(exactly = 1) { doAlertCheck(any<Context>(), "final") }
        wentAsync = shadowOf(receiver).wentAsync()
        return shadowOf(receiver).originalPendingResult
    }

    private var wentAsync = false

    @Test
    @Config(sdk = [35])
    fun `the receiver isn't over until an alert that it sends is done`() {
        val alert = CountDownLatch(1)
        every { doAlertCheck(any<Context>(), any()) } answers { AlertFromAlarm.running = alert }

        val broadcast = Shadow.extract<ShadowBroadcastPendingResult>(deliverBySystem()).future

        assertTrue(wentAsync)
        Thread.sleep(200)
        assertFalse("the alert is still being sent", broadcast.isDone)

        alert.countDown()
        broadcast.get(5, TimeUnit.SECONDS)
    }

    @Test
    @Config(sdk = [35])
    fun `the receiver is over right away when the service sends the alert`() {
        deliverBySystem()

        assertFalse(wentAsync)
    }

    @Test fun `onReceive swallows exceptions from doAlertCheck`() {
        // BroadcastReceiver.onReceive must not throw — we log and move on.
        // Verified by asserting onReceive returns normally.
        every { doAlertCheck(any<Context>(), any()) } throws RuntimeException("boom")
        val intent = Intent().putExtra("AlarmStage", "periodic")

        AlarmReceiver().onReceive(appCtx, intent)  // must not throw
    }

    @Test fun `final alarm that fired way after schedule downgrades to periodic`() {
        // The stale-final heuristic: if delaySeconds > followupMinutes*60, stage
        // is downgraded. Followup default is 60 min = 3600s. Simulate a delay
        // of 2 hours.
        val now = System.currentTimeMillis()
        val twoHoursAgo = now - 2 * 60 * 60 * 1000L
        val intent = Intent()
            .putExtra("AlarmStage", "final")
            .putExtra("AlarmTimestamp", twoHoursAgo)

        AlarmReceiver().onReceive(appCtx, intent)

        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
        verify(exactly = 0) { doAlertCheck(any<Context>(), "final") }
    }

    @Test fun `fresh final alarm stays final`() {
        // Fired on time (delaySeconds near 0). The rule keeps it as final.
        val intent = Intent()
            .putExtra("AlarmStage", "final")
            .putExtra("AlarmTimestamp", System.currentTimeMillis())

        AlarmReceiver().onReceive(appCtx, intent)

        verify(exactly = 1) { doAlertCheck(any<Context>(), "final") }
    }

    // --- background SEND_SMS permission check (issue #192) -----------------

    private val enabledContactJson =
        """[{"phoneNumber":"5550100","alertMessage":"test","isEnabled":true,"includeLocation":false}]"""

    private fun seedSmsContact(json: String = enabledContactJson) {
        getAppSharedPreferences(appCtx).edit()
            .putString("PHONE_NUMBER_SETTINGS", json)
            .commit()
    }

    private fun grantPermissions(vararg permissions: String) {
        shadowOf(appCtx as Application).grantPermissions(*permissions)
    }

    private fun hasPermissionNotification(): Boolean {
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return shadowOf(nm).getNotification(null, AppController.PERMISSION_REVOKED_NOTIFICATION_ID) != null
    }

    @Test fun `revoked SMS permission with enabled contact posts a notification`() {
        // POST_NOTIFICATIONS granted so the helper can post; SEND_SMS not granted
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        seedSmsContact()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("permission-revoked notification should be posted",
            hasPermissionNotification())
        assertNotEquals("notified-at marker should be written",
            0L, getAppSharedPreferences(appCtx).getLong("sms_permission_notified_at", 0L))
        // the alert check must still run — the permission check never blocks it
        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
    }

    @Test fun `revoked SMS permission without any enabled contact stays silent`() {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        seedSmsContact("""[{"phoneNumber":"5550100","alertMessage":"test","isEnabled":false,"includeLocation":false}]""")

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("no notification expected when no enabled contact",
            !hasPermissionNotification())
    }

    @Test fun `revoked SMS permission notifies at most once per day`() {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        seedSmsContact()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))
        val firstNotifiedAt = getAppSharedPreferences(appCtx).getLong("sms_permission_notified_at", 0L)

        // clear the posted notification, then fire again — the rate limit
        // (not the still-posted guard) must prevent a second post
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("no second notification within 24h", !hasPermissionNotification())
        assertEquals("notified-at marker unchanged on rate-limited run",
            firstNotifiedAt,
            getAppSharedPreferences(appCtx).getLong("sms_permission_notified_at", 0L))
    }

    @Test fun `granted SMS permission clears the notified marker`() {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        seedSmsContact()
        getAppSharedPreferences(appCtx).edit()
            .putLong("sms_permission_notified_at", 12345L)
            .commit()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("no notification when permission is granted", !hasPermissionNotification())
        assertEquals("marker cleared once permission is granted again",
            0L, getAppSharedPreferences(appCtx).getLong("sms_permission_notified_at", 0L))
    }

    // --- background restriction check (issue #194) ----------------------------

    private fun setBackgroundRestricted(restricted: Boolean) {
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(am).setBackgroundRestricted(restricted)
    }

    private fun hasBackgroundRestrictedNotification(): Boolean {
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return shadowOf(nm).getNotification(null, AppController.BACKGROUND_RESTRICTED_NOTIFICATION_ID) != null
    }

    @Test fun `background restriction posts a notification and still runs the check`() {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        setBackgroundRestricted(true)

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("background-restricted notification should be posted",
            hasBackgroundRestrictedNotification())
        assertNotEquals("notified-at marker should be written",
            0L, getAppSharedPreferences(appCtx).getLong("background_restricted_notified_at", 0L))
        // the alert check must still run - the warning never blocks it
        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
    }

    @Test fun `background restriction notifies at most once per day`() {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        setBackgroundRestricted(true)

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))
        val firstNotifiedAt = getAppSharedPreferences(appCtx).getLong("background_restricted_notified_at", 0L)

        // clear the posted notification, then fire again - the rate limit
        // (not the still-posted guard) must prevent a second post
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("no second notification within 24h", !hasBackgroundRestrictedNotification())
        assertEquals("notified-at marker unchanged on rate-limited run",
            firstNotifiedAt,
            getAppSharedPreferences(appCtx).getLong("background_restricted_notified_at", 0L))
    }

    @Test fun `unrestricted background clears the notified marker`() {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        setBackgroundRestricted(false)
        getAppSharedPreferences(appCtx).edit()
            .putLong("background_restricted_notified_at", 12345L)
            .commit()

        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))

        assertTrue("no notification when not restricted", !hasBackgroundRestrictedNotification())
        assertEquals("marker cleared once the restriction is lifted",
            0L, getAppSharedPreferences(appCtx).getLong("background_restricted_notified_at", 0L))
    }

    // --- background SIM check (issue #260) ------------------------------------

    private val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun setSimState(state: Int) {
        shadowOf(appCtx.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
            .setSimState(0, state)
    }

    private fun hasSimNotification() =
        shadowOf(nm).getNotification(null, AppController.NO_USABLE_SIM_NOTIFICATION_ID) != null

    private fun simNotifiedAt() =
        getDeviceProtectedPreferences(appCtx).getLong("no_usable_sim_notified_at", 0L)

    private fun checkWithSim(state: Int) {
        grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        setSimState(state)
        AlarmReceiver().onReceive(appCtx, Intent().putExtra("AlarmStage", "periodic"))
    }

    @Test fun `a locked SIM posts a notification and still runs the check`() {
        seedSmsContact()

        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)

        assertTrue(hasSimNotification())
        assertNotEquals(0L, simNotifiedAt())
        verify(exactly = 1) { doAlertCheck(any<Context>(), "periodic") }
    }

    @Test fun `a locked SIM without an enabled SMS contact stays silent`() {
        seedSmsContact("""[{"phoneNumber":"5550100","alertMessage":"test","isEnabled":false,"includeLocation":false}]""")

        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)

        assertFalse(hasSimNotification())
    }

    @Test fun `a locked SIM notifies at most once per day`() {
        seedSmsContact()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        val firstNotifiedAt = simNotifiedAt()
        nm.cancelAll()

        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertFalse("no second notification within 24h", hasSimNotification())
        assertEquals(firstNotifiedAt, simNotifiedAt())

        getDeviceProtectedPreferences(appCtx).edit()
            .putLong("no_usable_sim_notified_at", System.currentTimeMillis() - 25 * 60 * 60_000L)
            .commit()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertTrue("it is said again the next day", hasSimNotification())
    }

    @Test fun `a locked SIM is said again the next day when the first notification is still there`() {
        fun notification() =
            shadowOf(nm).getNotification(null, AppController.NO_USABLE_SIM_NOTIFICATION_ID)
        seedSmsContact()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        val first = notification()

        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertSame("not within 24h", first, notification())

        getDeviceProtectedPreferences(appCtx).edit()
            .putLong("no_usable_sim_notified_at", System.currentTimeMillis() - 25 * 60 * 60_000L)
            .commit()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertNotSame("Android only makes a sound for a new one", first, notification())
    }

    @Test fun `a warning about the SIM that could not be shown doesn't count`() {
        seedSmsContact()
        shadowOf(nm).setNotificationsEnabled(false)
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertEquals(0L, simNotifiedAt())

        // Android drops it, the shadow doesn't
        nm.cancelAll()
        shadowOf(nm).setNotificationsEnabled(true)
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertTrue(hasSimNotification())
    }

    @Test fun `without an SMS contact the warning about the SIM is taken back`() {
        seedSmsContact()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)

        seedSmsContact("[]")
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)

        assertFalse(hasSimNotification())
        assertEquals(0L, simNotifiedAt())
    }

    @Test fun `a SIM that works again takes the warning back and the next failure notifies at once`() {
        seedSmsContact()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)

        checkWithSim(TelephonyManager.SIM_STATE_READY)
        assertFalse(hasSimNotification())
        assertEquals(0L, simNotifiedAt())

        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertTrue(hasSimNotification())
    }

    @Test fun `a warning from before the first unlock is taken back after it`() {
        // the phone restarted and waits for both the SIM's PIN and its own
        val userManager = shadowOf(appCtx.getSystemService(Context.USER_SERVICE) as UserManager)
        seedSmsContact()
        userManager.setUserUnlocked(false)
        getDeviceProtectedPreferences(appCtx).edit()
            .putBoolean("enabled", true)
            .putString("PHONE_NUMBER_SETTINGS", enabledContactJson)
            .commit()
        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertTrue(hasSimNotification())

        userManager.setUserUnlocked(true)
        checkWithSim(TelephonyManager.SIM_STATE_READY)

        assertFalse(hasSimNotification())
    }

    @Test fun `a SIM state that isn't certain changes nothing`() {
        seedSmsContact()
        checkWithSim(TelephonyManager.SIM_STATE_UNKNOWN)
        assertFalse(hasSimNotification())

        checkWithSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        val notifiedAt = simNotifiedAt()
        checkWithSim(TelephonyManager.SIM_STATE_UNKNOWN)

        assertTrue(hasSimNotification())
        assertEquals(notifiedAt, simNotifiedAt())
    }
}
