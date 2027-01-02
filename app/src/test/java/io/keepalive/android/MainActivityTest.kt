package io.keepalive.android

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.Application
import android.app.Dialog
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.telephony.TelephonyManager
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.keepalive.android.receivers.AlarmReceiver
import io.keepalive.android.receivers.AreYouThereRepostReceiver
import io.keepalive.android.testing.fakeUsageEvent
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSettings

/**
 * Behavioral Robolectric tests for [MainActivity].
 *
 * Focus: the non-UI side-effects — the `createAlertCheckIntent` factory, and
 * the Direct-Boot-notification safety-net check run from `onResume`. Full UI
 * flows stay in the Espresso instrumented tests (AppScreenshotsInstrumentedTest).
 */
@RunWith(RobolectricTestRunner::class)
class MainActivityTest {

    private val appCtx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        // Mock out acknowledge so we don't trigger AlarmManager wiring
        mockkObject(AcknowledgeAreYouThere)
        every { AcknowledgeAreYouThere.acknowledge(any()) } returns Unit
        // Clean prefs
        getAppSharedPreferences(appCtx).edit().clear().commit()
        getDeviceProtectedPreferences(appCtx).edit().clear().commit()
    }

    // the activities the permission tests launch, closed again afterwards: one left open
    //  with its dialogs keeps its memory for the rest of the test run
    private val launched = mutableListOf<ActivityController<MainActivity>>()

    private fun launchMain(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java).setup().also { launched.add(it) }

    @After fun tearDown() {
        launched.forEach { it.close() }
        unmockkObject(AcknowledgeAreYouThere)
    }

    // ---- createAlertCheckIntent --------------------------------------------

    @Test fun `createAlertCheckIntent targets MainActivity with the right flags and extra`() {
        val intent = MainActivity.createAlertCheckIntent(appCtx)

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0)
        // Don't assert on the extra name (it's private); just that some extra is present.
        assertTrue("should carry the AlertCheck extra",
            intent.extras?.keySet()?.isNotEmpty() == true)
    }

    // ---- onCreate → saved alarm without an alarm behind it -----------------

    // what a backup restored on a new phone or a force stop leaves: the settings and the
    //  saved time, but no alarm
    private fun saveAlarmTime(timestamp: Long, stage: String? = null) {
        getAppSharedPreferences(appCtx).edit()
            .putBoolean("enabled", true)
            .putLong("NextAlarmTimestamp", timestamp)
            .commit()
        // a phone to phone transfer brings this copy along, a cloud backup doesn't
        if (stage != null) {
            getDeviceProtectedPreferences(appCtx).edit()
                .putLong("NextAlarmTimestamp", timestamp)
                .putString("last_alarm_stage", stage)
                .commit()
        }
    }

    private fun scheduledAlarms(receiver: Class<*> = AlarmReceiver::class.java) =
        shadowOf(appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms
            .filter { shadowOf(it.operation).savedIntent.component?.className == receiver.name }

    private fun savedStage() =
        getDeviceProtectedPreferences(appCtx).getString("last_alarm_stage", null)

    private val inTenHours = System.currentTimeMillis() + 10 * 60 * 60_000L

    @Test fun `opening the app after restoring a cloud backup starts monitoring`() {
        saveAlarmTime(inTenHours)

        launchMain()

        assertEquals("the main screen shows a countdown, so there has to be an alarm",
            1, scheduledAlarms().size)
        assertEquals("periodic", savedStage())
    }

    @Test fun `a restored phone isn't monitored until usage access is granted again`() {
        // the app can't see any activity without it, so the contacts would get an alert
        //  while the phone is in use
        setUsageAccess(AppOpsManager.MODE_IGNORED)
        saveAlarmTime(inTenHours)

        val controller = launchMain()
        assertEquals(0, scheduledAlarms().size)

        setUsageAccess(AppOpsManager.MODE_ALLOWED)
        controller.leaveAndComeBack()
        assertEquals(1, scheduledAlarms().size)
    }

    @Test fun `opening the app after a phone to phone transfer puts the same alarm back`() {
        saveAlarmTime(inTenHours, stage = "final")

        launchMain()

        assertEquals(1, scheduledAlarms().size)
        assertEquals("final", savedStage())
        assertEquals(inTenHours,
            getAppSharedPreferences(appCtx).getLong("NextAlarmTimestamp", 0L))
    }

    @Test fun `opening the app puts back an alarm that Android dropped`() {
        // no longer allowing exact alarms cancels them, but the PendingIntent can stay
        getAppSharedPreferences(appCtx).edit().putBoolean("enabled", true).commit()
        setAlarm(appCtx, System.currentTimeMillis(), 600, "periodic")
        (appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
            .cancel(scheduledAlarms().single().operation!!)
        assertEquals(0, scheduledAlarms().size)

        launchMain()

        assertEquals(1, scheduledAlarms().size)
    }

    private fun postedPrompt() =
        shadowOf(appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .getNotification(AppController.ARE_YOU_THERE_NOTIFICATION_ID)

    @Test fun `opening the app shows a prompt again that was lost along with the alarm`() {
        // a force stop removes both. without the prompt the alert would go out with
        //  nothing to answer
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        saveAlarmTime(inTenHours, stage = "final")

        launchMain()

        assertNotNull(postedPrompt())
    }

    @Test fun `opening the app leaves a prompt that is showing alone`() {
        // tapping the prompt opens the app too
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        saveAlarmTime(inTenHours, stage = "final")
        AlertNotificationHelper(appCtx).sendNotification(
            "Are you still there?", "Tap here", AppController.ARE_YOU_THERE_NOTIFICATION_ID)
        val prompt = postedPrompt()

        launchMain()

        assertSame(prompt, postedPrompt())
        assertEquals(1, scheduledAlarms().size)
    }

    @Test fun `opening the app during a phone call does not bring the prompt back early`() {
        // the prompt only steps aside for a call when exact alarms are allowed
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        saveAlarmTime(inTenHours, stage = "final")
        getDeviceProtectedPreferences(appCtx).edit()
            .putBoolean("prompt_paused_for_call", true).commit()

        launchMain()

        assertNull(postedPrompt())
        assertTrue(getDeviceProtectedPreferences(appCtx).getBoolean("prompt_paused_for_call", false))
        assertEquals(1, scheduledAlarms().size)
        // the timer brings the prompt back after the call. the call can be over already and
        //  the alert close, so it can't wait for the usual minute
        val timer = scheduledAlarms(AreYouThereRepostReceiver::class.java).single()
        assertTrue(timer.triggerAtMs - System.currentTimeMillis() <= 5_000L)
    }

    @Test fun `opening the app does not restart monitoring once the saved time has passed`() {
        // the main screen offers Restart Monitoring for this. it is also what an alert that
        //  was sent leaves behind, and that must stay disarmed (issue #181)
        saveAlarmTime(System.currentTimeMillis() - 60_000L)

        launchMain()

        assertEquals(0, scheduledAlarms().size)
    }

    // ---- onResume → Direct-Boot safety net ---------------------------------

    @Test fun `opening the app with no pending flag does NOT call acknowledge`() {
        getDeviceProtectedPreferences(appCtx).edit()
            .putBoolean("direct_boot_notification_pending", false)
            .commit()
        // Just needed to exercise onResume without inflating the full activity.
        // (We don't go through Robolectric.buildActivity here because it pulls
        // in the whole view hierarchy and permission manager, which adds a lot
        // of setup for a single assertion. Instead, directly call the same
        // code path that onResume routes through.)

        // We can exercise the public safety-net via the app's entry point:
        // creating + resuming a MainActivity instance.
        try {
            Robolectric.buildActivity(MainActivity::class.java).create().resume()
        } catch (_: Throwable) {
            // Activity may fail to inflate certain views under Robolectric; the
            // safety-net check runs near the top of onResume before most UI code.
        }

        verify(exactly = 0) { AcknowledgeAreYouThere.acknowledge(any()) }
    }

    @Test fun `opening the app with a pending flag acknowledges and clears it`() {
        getDeviceProtectedPreferences(appCtx).edit()
            .putBoolean("direct_boot_notification_pending", true)
            .commit()

        try {
            Robolectric.buildActivity(MainActivity::class.java).create().resume()
        } catch (_: Throwable) {
            // See note above
        }

        verify(atLeast = 1) { AcknowledgeAreYouThere.acknowledge(any()) }
    }

    // ---- the warning about the SIM (issue #260) ------------------------------

    private fun launchMonitoring(simState: Int): MainActivity {
        // the phone was just used and nothing else is wrong
        shadowOf(appCtx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).addEvent(
            fakeUsageEvent(packageName = "android", timeStamp = System.currentTimeMillis() - 60_000L,
                eventType = UsageEvents.Event.KEYGUARD_HIDDEN))
        shadowOf(appCtx as Application)
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        setUsageAccess(AppOpsManager.MODE_ALLOWED)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        shadowOf(appCtx.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
            .setSimState(0, simState)
        getAppSharedPreferences(appCtx).edit()
            .putBoolean(PrefKeys.ARE_YOU_THERE_OVERLAY_ENABLED, false)
            .putString(PrefKeys.PHONE_NUMBER_SETTINGS,
                """[{"phoneNumber":"5550100","alertMessage":"x","isEnabled":true,"includeLocation":false}]""")
            .commit()
        saveAlarmTime(inTenHours)

        return launchMain().get()
    }

    private fun MainActivity.textOf(id: Int) = findViewById<TextView>(id).text.toString()

    @Test fun `the main screen says so when the SIM can't send`() {
        val activity = launchMonitoring(TelephonyManager.SIM_STATE_PIN_REQUIRED)

        assertEquals(appCtx.getString(R.string.monitoring_no_usable_sim_title),
            activity.textOf(R.id.textviewMonitoringStatus))
        assertEquals(appCtx.getString(R.string.monitoring_no_usable_sim_message),
            activity.textOf(R.id.textviewMonitoringMessage))
    }

    @Test fun `the main screen doesn't warn about a SIM that works or that it isn't sure about`() {
        for (state in listOf(TelephonyManager.SIM_STATE_READY, TelephonyManager.SIM_STATE_UNKNOWN)) {
            val activity = launchMonitoring(state)

            // the line below the title is only there when nothing else is wrong
            assertNotEquals("state $state", appCtx.getString(R.string.monitoring_no_usable_sim_title),
                activity.textOf(R.id.textviewMonitoringStatus))
            assertTrue(activity.textOf(R.id.textviewMonitoringMessage)
                .startsWith(appCtx.getString(R.string.monitoring_active_message).substringBefore("%")))
        }
    }

    // the notification from an earlier check
    private fun postSimWarning() {
        getDeviceProtectedPreferences(appCtx).edit()
            .putLong(PrefKeys.NO_USABLE_SIM_NOTIFIED_AT, System.currentTimeMillis()).commit()
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        AlertNotificationHelper(appCtx)
            .sendNotification("No SIM", "x", AppController.NO_USABLE_SIM_NOTIFICATION_ID)
        assertTrue(hasSimWarning())
    }

    private fun hasSimWarning() =
        (appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .activeNotifications.any { it.id == AppController.NO_USABLE_SIM_NOTIFICATION_ID }

    @Test fun `opening the app takes the SIM notification back, but only if the SIM works`() {
        for (state in listOf(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_UNKNOWN)) {
            postSimWarning()
            launchMonitoring(state)
            assertTrue("state $state", hasSimWarning())
        }

        launchMonitoring(TelephonyManager.SIM_STATE_READY)
        assertEquals(false, hasSimWarning())
        assertEquals(0L, getDeviceProtectedPreferences(appCtx)
            .getLong(PrefKeys.NO_USABLE_SIM_NOTIFIED_AT, 0L))
    }

    @Test fun `turning monitoring off takes the SIM notification back`() {
        postSimWarning()
        val activity = launchMonitoring(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertTrue(hasSimWarning())

        // the setting is on another screen
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.ENABLED, false).commit()
        launched.single { it.get() === activity }.pause().resume()

        assertEquals(false, hasSimWarning())
    }

    // ---- Grant Permissions asks for one permission after another ------------

    private fun setUsageAccess(mode: Int) =
        shadowOf(appCtx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(),
            appCtx.packageName,
            mode
        )

    private fun launchNeedingPermissions(): ActivityController<MainActivity> {
        // a fresh install on API 33+: notifications and usage access are both missing
        shadowOf(appCtx as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        setUsageAccess(AppOpsManager.MODE_IGNORED)
        return launchMain()
    }

    private fun showingDialogs(): List<Dialog> = ShadowDialog.getShownDialogs().filter { it.isShowing }

    private fun Dialog.title(): String =
        findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString()

    private fun Dialog.press(button: Int) {
        (this as AlertDialog).getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // what the activity goes through when the user comes back from a settings page
    private fun ActivityController<MainActivity>.leaveAndComeBack() {
        pause().resume()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // and from the system permission dialog, which hands over its result before the
    //  activity resumes. a first refusal can be asked again; a permanent one can't,
    //  and Android tells the two apart by whether a rationale should be shown
    private fun ActivityController<MainActivity>.comeBackDenied(permission: String, permanently: Boolean) {
        shadowOf(appCtx.packageManager).setShouldShowRequestPermissionRationale(permission, !permanently)
        pause()
        get().onRequestPermissionsResult(0, arrayOf(permission), intArrayOf(PackageManager.PERMISSION_DENIED))
        resume()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun usageAccessTitle() = appCtx.getString(R.string.permission_usage_access_title)

    @Test fun `Grant Permissions shows one request at a time`() {
        // requests shown on top of each other launch together and Android drops all but one
        val controller = launchNeedingPermissions()

        controller.get().findViewById<View>(R.id.permissionsButton).performClick()

        assertEquals(
            listOf(appCtx.getString(R.string.permission_post_notifications_title)),
            showingDialogs().map { it.title() }
        )
    }

    @Test fun `the next request follows when the user comes back from a refused one`() {
        val controller = launchNeedingPermissions()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()

        showingDialogs().single().press(AlertDialog.BUTTON_POSITIVE)
        controller.comeBackDenied(Manifest.permission.POST_NOTIFICATIONS, permanently = false)

        // notifications weren't granted, but they were asked for, so the pass moves on
        assertEquals(listOf(usageAccessTitle()), showingDialogs().map { it.title() })
    }

    @Test fun `cancelling a request moves on to the next one`() {
        // otherwise a permission the user doesn't want would keep the button from ever
        //  reaching the ones behind it
        val controller = launchNeedingPermissions()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()

        showingDialogs().single().press(AlertDialog.BUTTON_NEGATIVE)

        assertEquals(listOf(usageAccessTitle()), showingDialogs().map { it.title() })
    }

    @Test fun `a permanently denied permission sends the user to settings instead of the next request`() {
        val controller = launchNeedingPermissions()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()

        showingDialogs().single().press(AlertDialog.BUTTON_POSITIVE)
        controller.comeBackDenied(Manifest.permission.POST_NOTIFICATIONS, permanently = true)

        // one dialog, about the denied permission, not the next request on top of it
        assertEquals(
            listOf(appCtx.getString(R.string.permission_post_notifications_title)),
            showingDialogs().map { it.title() }
        )
        assertEquals(
            appCtx.getString(R.string.go_to_settings),
            (showingDialogs().single() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).text.toString()
        )
    }

    @Test fun `a permanently denied permission does not hold up the rest when cancelled`() {
        val controller = launchNeedingPermissions()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()
        showingDialogs().single().press(AlertDialog.BUTTON_POSITIVE)
        controller.comeBackDenied(Manifest.permission.POST_NOTIFICATIONS, permanently = true)

        showingDialogs().single().press(AlertDialog.BUTTON_NEGATIVE)

        assertEquals(listOf(usageAccessTitle()), showingDialogs().map { it.title() })
    }

    @Test fun `the pass carries on after the app settings page for a permanently denied permission`() {
        val controller = launchNeedingPermissions()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()
        showingDialogs().single().press(AlertDialog.BUTTON_POSITIVE)
        controller.comeBackDenied(Manifest.permission.POST_NOTIFICATIONS, permanently = true)

        showingDialogs().single().press(AlertDialog.BUTTON_POSITIVE)
        controller.leaveAndComeBack()

        assertEquals(listOf(usageAccessTitle()), showingDialogs().map { it.title() })
    }

    @Test fun `the pass carries on after the activity is recreated`() {
        // rotating the device on a settings page recreates the activity underneath
        val controller = launchNeedingPermissions()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()
        showingDialogs().single().press(AlertDialog.BUTTON_POSITIVE)

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(usageAccessTitle()), showingDialogs().map { it.title() })
    }

    @Test fun `background location that can't be asked for yet does not hold up the rest`() {
        // it needs fine location first. with that refused there is nothing to show for
        //  it, and the pass used to stop there without a dialog
        val app = shadowOf(appCtx as Application)
        app.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowSettings.setCanDrawOverlays(false)
        getAppSharedPreferences(appCtx).edit()
            .putBoolean(PrefKeys.LOCATION_ENABLED, true)
            .putBoolean(PrefKeys.ARE_YOU_THERE_OVERLAY_ENABLED, true)
            .commit()
        val controller = launchMain()
        controller.get().findViewById<View>(R.id.permissionsButton).performClick()
        assertEquals(
            listOf(appCtx.getString(R.string.permission_access_fine_location_title)),
            showingDialogs().map { it.title() }
        )

        showingDialogs().single().press(AlertDialog.BUTTON_NEGATIVE)

        assertEquals(
            listOf(appCtx.getString(R.string.permission_manage_overlay_title)),
            showingDialogs().map { it.title() }
        )
    }
}
