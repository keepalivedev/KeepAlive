package io.keepalive.android

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.view.MotionEvent
import androidx.appcompat.widget.SwitchCompat
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import io.keepalive.android.receivers.AlertSmsRetryReceiver
import io.keepalive.android.receivers.SMSSentReceiver
import io.keepalive.android.testing.fakeUsageEvent
import io.keepalive.android.testing.installPendingResult
import io.keepalive.android.testing.pendingResultWithCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * An alert SMS that fails is sent again (issue #211). Android reports a text that can't go
 * out right away, with the radio off for example, as failed and forgets about it. The
 * alert used to be lost with it.
 *
 * The tests go through the receivers: the one Android reports each result to and the one
 * the retry alarm starts. Everything between those two is read back from the preferences,
 * so each step also stands for a process that was started again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36])
class AlertSmsRetryTest {

    private val SMS_ALERT_SENDER_KT = "io.keepalive.android.SmsAlertSenderKt"
    private val UTILITY_FUNCTIONS_KT = "io.keepalive.android.UtilityFunctionsKt"

    private val appCtx: Context = ApplicationProvider.getApplicationContext()
    private val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val usm = appCtx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    private val shadowAlarm =
        shadowOf(appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)

    private val ann = "+15550000001"
    private val bob = "+15550000002"
    private val dialer = "com.example.dialer"

    private class SentSms(val phone: String, val text: String, val sentIntents: List<PendingIntent>)

    // starts in the past because usage events can only be found up to the real time
    private var now = System.currentTimeMillis() - 3 * 3_600_000L

    // everything that was handed to Android, in order
    private val sent = mutableListOf<SentSms>()

    // texts with a | in them take two parts
    private val sms: SmsManager = mockk(relaxed = true) {
        every { divideMessage(any()) } answers { ArrayList(firstArg<String>().split("|")) }
        every { sendTextMessage(any(), any(), any(), any(), any()) } answers {
            sent.add(SentSms(firstArg(), thirdArg(), listOfNotNull(arg<PendingIntent?>(3))))
        }
        every { sendMultipartTextMessage(any(), any(), any(), any(), any()) } answers {
            sent.add(SentSms(firstArg(), thirdArg<ArrayList<String>>().joinToString("|"),
                arg<ArrayList<PendingIntent>?>(3).orEmpty()))
        }
    }

    @Before fun setUp() {
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        nm.cancelAll()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        mockkStatic(SMS_ALERT_SENDER_KT)
        every { getSMSManager(any()) } returns sms
        mockkObject(AlertSmsQueue)
        every { AlertSmsQueue.now() } answers { now }
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.ENABLED, true).commit()
        seedContacts(contact(ann))
    }

    @After fun tearDown() {
        unmockkObject(AlertSmsQueue)
        unmockkStatic(SMS_ALERT_SENDER_KT)
    }

    // ---- helpers -----------------------------------------------------------

    private fun contact(phone: String, text: String = "help", includeLocation: Boolean = false) =
        SMSEmergencyContactSetting(phone, text, true, includeLocation)

    private fun seedContacts(vararg contacts: SMSEmergencyContactSetting) {
        getAppSharedPreferences(appCtx).edit()
            .putString(PrefKeys.PHONE_NUMBER_SETTINGS, Gson().toJson(contacts.toList()))
            .commit()
    }

    private fun monitorApp(vararg packageNames: String) {
        getAppSharedPreferences(appCtx).edit()
            .putString(PrefKeys.APPS_TO_MONITOR,
                Gson().toJson(packageNames.map { MonitoredAppDetails(it, "App", 0L, "") }))
            .commit()
    }

    private fun setUpCall() {
        shadowOf(appCtx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager)
            .setDefaultDialer(dialer)
        getAppSharedPreferences(appCtx).edit().putString(PrefKeys.CONTACT_PHONE, bob).commit()
    }

    private fun sendAlert(alertAt: Long = now): Long {
        AlertMessageSender(appCtx).sendAlertMessage(alertAt = alertAt)
        return alertAt
    }

    // the alarm sends the alert itself when Android doesn't start the service
    private fun sendAlertWithoutService() {
        val context = object : ContextWrapper(appCtx) {
            override fun startForegroundService(service: Intent): ComponentName? = null
        }
        ProductionAlertCheckDeps(context).dispatchFinalAlert(
            getAppSharedPreferences(appCtx), now, 12f, mutableListOf())

        // on a thread of its own
        assertTrue(AlertFromAlarm.running!!.await(10, TimeUnit.SECONDS))
        AlertFromAlarm.running = null
    }

    // what Android does with a sentIntent once it knows how the sending went
    private fun report(text: SentSms, resultCode: Int, part: Int = 0) {
        val intent = shadowOf(text.sentIntents[part]).savedIntent
        val receiver = SMSSentReceiver()
        receiver.installPendingResult(pendingResultWithCode(resultCode))
        receiver.onReceive(appCtx, intent)
    }

    private fun retryAlarm() = shadowAlarm.scheduledAlarms.firstOrNull {
        shadowOf(it.operation).savedIntent.component?.className == AlertSmsRetryReceiver::class.java.name
    }

    private fun passTime(duration: Duration) {
        now += duration.toMillis()
        ShadowSystemClock.advanceBy(duration)
    }

    // let the time until the next retry pass, and fire its alarm. returns what it sent
    private fun fireRetry(): List<SentSms> {
        val alarm = retryAlarm()
        assertNotNull("a retry should be scheduled", alarm)
        passTime(
            Duration.ofMillis((alarm!!.triggerAtTime - SystemClock.elapsedRealtime()).coerceAtLeast(0)))
        (appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarm.operation!!)

        val before = sent.size
        AlertSmsRetryReceiver().onReceive(appCtx, Intent())
        return sent.drop(before)
    }

    private fun addEvent(eventType: Int, timestamp: Long, pkg: String = "android") {
        shadowOf(usm).addEvent(
            fakeUsageEvent(packageName = pkg, timeStamp = timestamp, eventType = eventType))
    }

    private fun isSaved(text: String) =
        getDeviceProtectedPreferences(appCtx).all.values.any { it.toString().contains(text) }

    private fun postedIds() = nm.activeNotifications.map { it.id }.toSet()

    private fun assertRetriesStopped() {
        assertTrue("nothing should be sent", fireRetry().isEmpty())
        assertNull("no further retry should be scheduled", retryAlarm())
    }

    // ---- a failed text is sent again ---------------------------------------

    @Test fun `a text that failed is sent again and then left alone`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        val retried = fireRetry()

        assertEquals(listOf(ann to "help"), retried.map { it.phone to it.text })
        report(retried.single(), Activity.RESULT_OK)
        assertNull("nothing is left to retry", retryAlarm())
        assertEquals(2, sent.size)
    }

    @Test fun `it is retried until it goes through`() {
        sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        repeat(10) {
            assertEquals(1, fireRetry().size)
            report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        }

        assertEquals(1, fireRetry().size)
        report(sent.last(), Activity.RESULT_OK)
        assertNull(retryAlarm())
    }

    @Test fun `an alert that went through leaves no alarm behind`() {
        seedContacts(contact(ann), contact(bob))
        sendAlert()

        sent.toList().forEach { report(it, Activity.RESULT_OK) }

        assertEquals(2, sent.size)
        assertNull(retryAlarm())
    }

    @Test fun `a contact who got the text is not texted again`() {
        seedContacts(contact(ann), contact(bob))
        sendAlert()
        report(sent.first { it.phone == ann }, SmsManager.RESULT_ERROR_RADIO_OFF)
        report(sent.first { it.phone == bob }, Activity.RESULT_OK)

        repeat(3) {
            assertEquals(listOf(ann), fireRetry().map { it.phone })
            report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)
        }
    }

    @Test fun `the text that is retried is the one from the alert`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        seedContacts(contact(bob, "something else"))

        assertEquals(listOf(ann to "help"), fireRetry().map { it.phone to it.text })
    }

    @Test fun `a test alert is not retried`() {
        AlertMessageSender(appCtx).sendAlertMessage()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        assertNull(retryAlarm())
        assertTrue(AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID in postedIds())
    }

    @Test fun `the alert service passes on which alert it is`() {
        val alertAt = now
        val service = Robolectric.buildService(AlertService::class.java,
            Intent(appCtx, AlertService::class.java)
                .putExtra(AlertService.EXTRA_ALERT_TRIGGER_TIMESTAMP, alertAt))
            .create()
            .startCommand(0, 1)

        // the alert is sent from a thread of its own
        val deadline = System.nanoTime() + 10_000_000_000L
        while (sent.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        assertEquals(1, fireRetry().size)
        service.get().onDestroy()
    }

    @Test fun `an alert that is sent without the service is retried too`() {
        seedContacts(contact(ann), contact(bob))
        sendAlertWithoutService()
        assertEquals(2, sent.size)
        report(sent.first { it.phone == ann }, SmsManager.RESULT_ERROR_RADIO_OFF)
        report(sent.first { it.phone == bob }, Activity.RESULT_OK)

        assertEquals(listOf(ann to "help"), fireRetry().map { it.phone to it.text })
        report(sent.last(), Activity.RESULT_OK)
        assertNull(retryAlarm())
    }

    @Test fun `a location that is sent without the service is retried too`() {
        seedContacts(contact(ann, includeLocation = true))
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.LOCATION_ENABLED, true).commit()
        mockkConstructor(LocationHelper::class)
        try {
            every { anyConstructed<LocationHelper>().getLocationAndExecute(any()) } returns Unit
            every { anyConstructed<LocationHelper>().locationResult } returns
                    LocationResult(1.0, 2.0, 3f, "", "at home")
            backgroundLocationLimitMs = 100L

            sendAlertWithoutService()
        } finally {
            backgroundLocationLimitMs = 35_000L
            unmockkConstructor(LocationHelper::class)
        }
        report(sent.single { it.text == "help" }, Activity.RESULT_OK)
        report(sent.single { it.text == "at home" }, SmsManager.RESULT_ERROR_RADIO_OFF)

        assertEquals(listOf("at home"), fireRetry().map { it.text })
    }

    @Test fun `a contact without a message is sent the default one again`() {
        seedContacts(contact(ann, text = ""))
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        assertEquals(listOf(appCtx.getString(R.string.default_alert_message)), fireRetry().map { it.text })
    }

    // ---- parts -------------------------------------------------------------

    @Test fun `a text with a part that failed is sent again as a whole`() {
        seedContacts(contact(ann, "first|second"))
        sendAlert()
        report(sent.single(), Activity.RESULT_OK, part = 0)
        report(sent.single(), SmsManager.RESULT_ERROR_NO_SERVICE, part = 1)

        assertEquals(listOf("first|second"), fireRetry().map { it.text })
        assertFalse("the contact didn't get the whole text",
            AppController.SMS_ALERT_SENT_NOTIFICATION_ID in postedIds())
    }

    @Test fun `a text counts as sent once every part is`() {
        seedContacts(contact(ann, "first|second"))
        sendAlert()

        report(sent.single(), Activity.RESULT_OK, part = 0)
        assertNotNull("one part is still out", retryAlarm())
        assertFalse(AppController.SMS_ALERT_SENT_NOTIFICATION_ID in postedIds())

        report(sent.single(), Activity.RESULT_OK, part = 1)
        assertNull(retryAlarm())
        assertTrue(AppController.SMS_ALERT_SENT_NOTIFICATION_ID in postedIds())
    }

    // ---- limits ------------------------------------------------------------

    @Test fun `a text that may have arrived is retried three times at most`() {
        sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_GENERIC_FAILURE)

        repeat(3) {
            assertEquals(1, fireRetry().size)
            report(sent.last(), SmsManager.RESULT_ERROR_GENERIC_FAILURE)
        }

        assertNull(retryAlarm())
        assertEquals(4, sent.size)
    }

    @Test fun `a text that can't be handed to Android is retried three times at most`() {
        every { sms.sendTextMessage(any(), any(), any(), any(), any()) } answers {
            sent.add(SentSms(firstArg(), thirdArg(), emptyList()))
            throw SecurityException("SEND_SMS denied")
        }
        sendAlert()

        repeat(3) { assertEquals(1, fireRetry().size) }

        assertNull(retryAlarm())
        assertTrue(AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID in postedIds())
    }

    @Test fun `retries end a day after the alert`() {
        val alertAt = sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        var lastSentAt = alertAt
        while (retryAlarm() != null) {
            if (fireRetry().isNotEmpty()) {
                lastSentAt = now
                report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)
            }
            assertTrue("this never ends", sent.size < 100)
        }

        val hours = (lastSentAt - alertAt) / 3_600_000.0
        assertTrue("the last one was after $hours hours", hours in 22.0..24.0)

        // every failed attempt is kept in the phone's messages app as a failed text
        assertTrue("${sent.size} attempts", sent.size <= 28)
    }

    @Test fun `an old alert is not sent when the phone was off for longer than a day`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        passTime(Duration.ofHours(25))

        assertRetriesStopped()
    }

    @Test fun `a text without a result is not sent again right away`() {
        sendAlert()

        assertTrue("it may be on its way", fireRetry().isEmpty())
    }

    @Test fun `a text that never gets a result is sent again after half an hour`() {
        val alertAt = sendAlert()

        while (fireRetry().isEmpty()) {
            assertTrue("no retry", now - alertAt < 3 * 3_600_000L)
        }

        assertTrue(now - alertAt >= 30 * 60_000L)
    }

    // ---- someone is there --------------------------------------------------

    @Test fun `unlocking the phone ends the retries`() {
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.KEYGUARD_HIDDEN, alertAt + 1_000L)

        assertRetriesStopped()
    }

    @Test fun `a phone that locks by itself is still retried`() {
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.KEYGUARD_SHOWN, alertAt + 1_000L)

        assertEquals(1, fireRetry().size)
    }

    @Test fun `using a monitored app ends the retries`() {
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 90_000L, "com.example.app")

        assertRetriesStopped()
    }

    @Test fun `an app that is used after an unlock counts right away`() {
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.KEYGUARD_HIDDEN, alertAt + 5_000L)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 6_000L, "com.example.app")

        assertRetriesStopped()
    }

    @Test fun `unlocking the phone with a monitored app in front counts too`() {
        setUpCall()
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        // it can come to the front just before the lock screen is gone
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 2_000L, dialer)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 90_000L, "com.example.app")
        addEvent(UsageEvents.Event.KEYGUARD_HIDDEN, alertAt + 90_100L)

        assertRetriesStopped()
    }

    @Test fun `an unlock does not make the alert's own call count`() {
        setUpCall()
        monitorApp(dialer)
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 5_000L, dialer)
        addEvent(UsageEvents.Event.KEYGUARD_HIDDEN, alertAt + 90_000L)

        assertEquals(1, fireRetry().size)
    }

    @Test fun `without a call the first use of a monitored app counts`() {
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 500L, "com.example.launcher")
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 90_000L, "com.example.app")

        assertRetriesStopped()
    }

    @Test fun `an app that comes back by itself does not end the retries`() {
        setUpCall()
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        // without a lock screen it is in front again when the prompt closes, and once more
        //  when the call ends
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 500L, "com.example.app")
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 2_000L, dialer)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 180_000L, "com.example.app")

        assertEquals(1, fireRetry().size)
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 240_000L, "com.example.app")
        assertRetriesStopped()
    }

    @Test fun `the first use of a monitored app counts once a short call has ended`() {
        val home = ComponentName("com.example.launcher", "Home")
        shadowOf(appCtx.packageManager).run {
            addActivityIfNotPresent(home)
            addIntentFilterForActivity(home, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            })
        }
        setUpCall()
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 2_000L, dialer)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 20_000L, home.packageName)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 90_000L, "com.example.app")

        assertRetriesStopped()
    }

    // Samsung has one, and Android 5.1 doesn't tell which app the phone app is
    @Test fun `a separate app for the call does not end the retries either`() {
        setUpCall()
        monitorApp("com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 2_000L, "com.example.incallui")
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 180_000L, "com.example.app")

        assertEquals(1, fireRetry().size)
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 240_000L, "com.example.app")
        assertRetriesStopped()
    }

    @Test fun `the alert's own phone call does not end the retries`() {
        setUpCall()
        monitorApp(dialer, "com.example.app")
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 5_000L, dialer)
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 90_000L, "com.example.app")

        assertEquals("the app placed that call", 1, fireRetry().size)
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        // that call has ended, this one is someone's
        addEvent(UsageEvents.Event.MOVE_TO_FOREGROUND, alertAt + 120_000L, dialer)
        assertRetriesStopped()
    }

    @Test fun `answering a prompt ends the retries`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        assertNotNull(retryAlarm())

        AcknowledgeAreYouThere.acknowledge(appCtx)

        assertNull(retryAlarm())
    }

    @Test fun `turning monitoring off ends the retries`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.ENABLED, false).commit()

        assertRetriesStopped()
    }

    @Test fun `turning monitoring off and on again does not bring the retries back`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        assertNotNull(retryAlarm())

        val switch: SwitchCompat = activity.get().findViewById(R.id.monitoringEnabledSwitch)
        switch.isChecked = false
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.ENABLED, true).commit()
        AlertSmsQueue.restoreAlarm(appCtx)

        assertNull(retryAlarm())
        activity.close()
    }

    @Test fun `touching the main screen ends the retries, seeing it does not`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        // a call or a notification can light up a phone that has the app open
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNotNull(retryAlarm())

        val touchedAt = SystemClock.uptimeMillis()
        activity.get().dispatchTouchEvent(
            MotionEvent.obtain(touchedAt, touchedAt, MotionEvent.ACTION_DOWN, 1f, 1f, 0))

        assertNull(retryAlarm())
        activity.close()
    }

    // ---- other alerts ------------------------------------------------------

    @Test fun `a newer alert takes the place of an older one`() {
        val first = sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)
        val oldText = sent.last()
        passTime(Duration.ofMinutes(1))
        sendAlert(first + 60_000L)
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        // a late result of the older alert says nothing about the newer one
        report(oldText, Activity.RESULT_OK)

        assertEquals("one text, not one for each alert", 1, fireRetry().size)
    }

    @Test fun `a newer alert without anyone to text ends the retries of the older one`() {
        val first = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        seedContacts()

        sendAlert(first + 60_000L)

        assertNull(retryAlarm())
    }

    @Test fun `a late location of an older alert does not take the place of a newer one`() {
        seedContacts(contact(ann, includeLocation = true))
        val first = sendAlert()
        passTime(Duration.ofMinutes(1))
        sendAlert(first + 60_000L)
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)

        AlertMessageSender(appCtx).sendLocationAlertMessage("on the hill", first)

        assertEquals(2, sent.size)
        assertEquals("help", fireRetry().single().text)
    }

    @Test fun `a redelivered alert does not text anyone twice`() {
        seedContacts(contact(ann), contact(bob))
        val alertAt = sendAlert()
        report(sent.first { it.phone == ann }, Activity.RESULT_OK)

        sendAlert(alertAt)

        assertEquals(2, sent.size)
    }

    // ---- location ----------------------------------------------------------

    @Test fun `a location text that failed is sent again after the alert text`() {
        seedContacts(contact(ann, includeLocation = true), contact(bob))
        val alertAt = sendAlert()
        AlertMessageSender(appCtx).sendLocationAlertMessage("on the hill", alertAt)
        assertEquals(3, sent.size)
        sent.toList().forEach { report(it, SmsManager.RESULT_ERROR_RADIO_OFF) }

        assertEquals(
            listOf(ann to "help", bob to "help", ann to "on the hill"),
            fireRetry().map { it.phone to it.text }
        )
    }

    @Test fun `a location that is found after someone was there is sent, but not retried`() {
        seedContacts(contact(ann, includeLocation = true))
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)

        AlertSmsQueue.stop(appCtx)
        AlertMessageSender(appCtx).sendLocationAlertMessage("on the hill", alertAt)
        assertEquals("on the hill", sent.last().text)
        assertFalse("it won't be needed again", isSaved("on the hill"))
        report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)
        AlertSmsQueue.restoreAlarm(appCtx)

        assertNull("neither text should be sent again", retryAlarm())
    }

    @Test fun `where someone was is not kept once it was sent`() {
        seedContacts(contact(ann, includeLocation = true))
        val alertAt = sendAlert()
        AlertMessageSender(appCtx).sendLocationAlertMessage("on the hill", alertAt)
        sent.toList().forEach { report(it, Activity.RESULT_OK) }

        assertFalse(isSaved("on the hill"))
    }

    @Test fun `where someone was is not kept once it was given up on`() {
        seedContacts(contact(ann, includeLocation = true))
        val alertAt = sendAlert()
        report(sent.last(), Activity.RESULT_OK)
        AlertMessageSender(appCtx).sendLocationAlertMessage("on the hill", alertAt)
        report(sent.last(), SmsManager.RESULT_ERROR_GENERIC_FAILURE)
        assertTrue(isSaved("on the hill"))

        repeat(3) { report(fireRetry().single(), SmsManager.RESULT_ERROR_GENERIC_FAILURE) }

        assertNull(retryAlarm())
        assertFalse(isSaved("on the hill"))
    }

    // ---- notifications -----------------------------------------------------

    @Test fun `the failure is taken back once every text went through`() {
        seedContacts(contact(ann), contact(bob))
        sendAlert()
        sent.toList().forEach { report(it, SmsManager.RESULT_ERROR_RADIO_OFF) }
        assertEquals(setOf(AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID), postedIds())

        val retried = fireRetry()
        report(retried[0], Activity.RESULT_OK)
        assertTrue("the other one has not been sent",
            AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID in postedIds())

        report(retried[1], Activity.RESULT_OK)
        assertEquals(setOf(AppController.SMS_ALERT_SENT_NOTIFICATION_ID), postedIds())
    }

    @Test fun `a late failure does not come back after the text went through`() {
        sendAlert()
        val late = sent.single()
        while (fireRetry().isEmpty()) { /* wait for it to be given up on */ }
        report(sent.last(), Activity.RESULT_OK)

        report(late, SmsManager.RESULT_ERROR_GENERIC_FAILURE)

        assertEquals(setOf(AppController.SMS_ALERT_SENT_NOTIFICATION_ID), postedIds())
    }

    // what is posted now. Android makes a sound for each new one
    private fun failure() = shadowOf(nm).getNotification(AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID)

    @Test fun `every alert that fails is shown again`() {
        sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        val first = failure()
        assertNotNull(first)

        passTime(Duration.ofHours(1))
        sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)

        assertNotSame("the old one has to be replaced", first, failure())
    }

    @Test fun `every test alert that fails is shown again`() {
        AlertMessageSender(appCtx).sendAlertMessage()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        val first = failure()
        assertNotNull(first)

        passTime(Duration.ofMinutes(19))
        AlertMessageSender(appCtx).sendAlertMessage()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)

        assertNotSame("the old one has to be replaced", first, failure())
    }

    @Test fun `a late failure of one test alert doesn't hide that of the next`() {
        AlertMessageSender(appCtx).sendAlertMessage()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        AlertMessageSender(appCtx).sendAlertMessage()

        report(sent[0], SmsManager.RESULT_ERROR_NO_SERVICE)
        nm.cancelAll()
        report(sent[1], SmsManager.RESULT_ERROR_NO_SERVICE)

        assertNotNull(failure())
    }

    @Test fun `results of two test alerts that come in mixed up show each of them once`() {
        seedContacts(contact(ann), contact(bob))
        AlertMessageSender(appCtx).sendAlertMessage()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        AlertMessageSender(appCtx).sendAlertMessage()

        report(sent[0], SmsManager.RESULT_ERROR_NO_SERVICE)
        report(sent[2], SmsManager.RESULT_ERROR_NO_SERVICE)
        val second = failure()
        assertNotNull(second)
        report(sent[1], SmsManager.RESULT_ERROR_NO_SERVICE)
        report(sent[3], SmsManager.RESULT_ERROR_NO_SERVICE)

        assertSame(second, failure())
    }

    @Test fun `an alert that fails for several contacts is shown once`() {
        seedContacts(contact(ann, "one|two"), contact(bob))
        for (send in listOf({ sendAlert(); Unit }, { AlertMessageSender(appCtx).sendAlertMessage() })) {
            nm.cancelAll()
            passTime(Duration.ofHours(1))
            val before = sent.size
            send()
            val texts = sent.drop(before)

            report(texts[0], SmsManager.RESULT_ERROR_NO_SERVICE, part = 0)
            val first = failure()
            assertNotNull(first)
            report(texts[0], SmsManager.RESULT_ERROR_NO_SERVICE, part = 1)
            report(texts[1], SmsManager.RESULT_ERROR_RADIO_OFF)

            assertSame(first, failure())
        }
    }

    @Test fun `sending the same alert again doesn't show it again`() {
        sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        val first = failure()

        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        assertSame(first, failure())

        // also not when the user has seen it
        nm.cancelAll()
        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        assertEquals(emptySet<Int>(), postedIds())
    }

    @Test fun `a failure that could not be shown is shown when it can be`() {
        sendAlert()
        shadowOf(nm).setNotificationsEnabled(false)
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)

        // Android drops it, the shadow doesn't
        nm.cancelAll()
        shadowOf(nm).setNotificationsEnabled(true)

        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        assertNotNull(failure())
    }

    @Test
    @Config(sdk = [36])
    fun `a failure is shown once the permission for it is granted`() {
        val app = shadowOf(appCtx as Application)
        sendAlert()
        app.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        assertNull(failure())

        app.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        assertNotNull(failure())
    }

    @Test fun `a text that can't even be handed over counts the same`() {
        every { sms.sendTextMessage(any(), any(), any(), any(), any()) } throws SecurityException("no")
        seedContacts(contact(ann), contact(bob))
        sendAlert()
        val first = failure()
        assertNotNull(first)

        fireRetry()
        assertSame(first, failure())

        passTime(Duration.ofHours(1))
        sendAlert()
        assertNotSame(first, failure())
    }

    @Test fun `a location that fails after the alert went through is shown`() {
        val alertAt = sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        report(fireRetry().single(), Activity.RESULT_OK)
        assertNull(failure())

        seedContacts(contact(ann, includeLocation = true))
        AlertMessageSender(appCtx).sendLocationAlertMessage("on the hill", alertAt)
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)

        assertNotNull(failure())
    }

    @Test fun `without an SMS manager every alert is shown, but not every retry`() {
        fun unable() = shadowOf(nm).getNotification(AppController.SMS_ALERT_SENT_NOTIFICATION_ID)
        sendAlert()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        nm.cancelAll()
        every { getSMSManager(any()) } returns null

        fireRetry()
        assertEquals("the same alert", emptySet<Int>(), postedIds())

        passTime(Duration.ofHours(1))
        sendAlert()
        val first = unable()
        assertNotNull(first)

        passTime(Duration.ofHours(1))
        sendAlert()
        assertNotSame(first, unable())
    }

    // ---- a restart ---------------------------------------------------------

    @Test fun `a restart puts the retry back and leaves monitoring off`() {
        getDeviceProtectedPreferences(appCtx).edit()
            .putString(PrefKeys.LAST_ALARM_STAGE, "alert_sent")
            .commit()
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        shadowAlarm.scheduledAlarms.clear()

        AlarmRecovery.restore(appCtx, AlarmRecovery.Source.BOOT)

        assertEquals("only the retry", 1, shadowAlarm.scheduledAlarms.size)
        assertEquals(1, fireRetry().size)
    }

    @Test fun `an alert that still fails after a restart is shown again, once`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_NO_SERVICE)

        // no notification survives a restart
        nm.cancelAll()
        AlarmRecovery.restore(appCtx, AlarmRecovery.Source.BOOT)

        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        assertNotNull(failure())

        // anything else that restores the alarm is not a restart
        nm.cancelAll()
        for (source in AlarmRecovery.Source.entries - AlarmRecovery.Source.BOOT) {
            AlarmRecovery.restore(appCtx, source)
            fireRetry()
            report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
            assertNull("$source", failure())
        }
    }

    // Android says that it restarted before the first unlock and again after it
    @Test fun `a failure from before the first unlock isn't shown again after it`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_NO_SERVICE)
        nm.cancelAll()
        AlarmRecovery.restore(appCtx, AlarmRecovery.Source.BOOT)
        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)
        val beforeUnlock = failure()
        assertNotNull(beforeUnlock)

        AlarmRecovery.restore(appCtx, AlarmRecovery.Source.BOOT)
        fireRetry()
        report(sent.last(), SmsManager.RESULT_ERROR_NO_SERVICE)

        assertSame(beforeUnlock, failure())
    }

    @Test fun `the watchdog does not put off a retry that is due`() {
        sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        repeat(6) {
            fireRetry()
            report(sent.last(), SmsManager.RESULT_ERROR_RADIO_OFF)
        }
        val due = retryAlarm()!!.triggerAtTime
        passTime(Duration.ofMinutes(20))

        AlarmRecovery.restore(appCtx, AlarmRecovery.Source.WATCHDOG)

        val difference = retryAlarm()!!.triggerAtTime - due
        assertTrue("moved by $difference ms", difference in -1_000L..1_000L)
    }

    @Test fun `a restart after everything was sent sets no alarm`() {
        getDeviceProtectedPreferences(appCtx).edit()
            .putString(PrefKeys.LAST_ALARM_STAGE, "alert_sent")
            .commit()
        sendAlert()
        report(sent.single(), Activity.RESULT_OK)

        AlarmRecovery.restore(appCtx, AlarmRecovery.Source.BOOT)

        assertEquals(0, shadowAlarm.scheduledAlarms.size)
    }

    @Test fun `it is retried before the first unlock after a restart`() {
        val alertAt = sendAlert()
        report(sent.single(), SmsManager.RESULT_ERROR_RADIO_OFF)
        syncPrefsToDeviceProtectedStorage(appCtx)

        // monitoring also takes a phone that locks by itself for activity
        getDeviceProtectedPreferences(appCtx).edit()
            .putLong(PrefKeys.LAST_ACTIVITY_TIMESTAMP, alertAt + 30_000L).commit()

        mockkStatic(UTILITY_FUNCTIONS_KT)
        every { isUserUnlocked(any()) } returns false
        every { getAppSharedPreferences(any()) } answers { getDeviceProtectedPreferences(firstArg()) }
        try {
            assertEquals(1, fireRetry().size)
        } finally {
            unmockkStatic(UTILITY_FUNCTIONS_KT)
        }
    }

    // Android delivers a result and the alarm to an app that isn't running only if the
    //  receiver is in the manifest, and before the first unlock only if it says so
    @Test fun `both receivers can start the app, also before the first unlock`() {
        for (receiver in listOf(SMSSentReceiver::class.java, AlertSmsRetryReceiver::class.java)) {
            val info = appCtx.packageManager.getReceiverInfo(
                ComponentName(appCtx, receiver), PackageManager.MATCH_DIRECT_BOOT_UNAWARE or
                        PackageManager.MATCH_DIRECT_BOOT_AWARE)

            assertTrue("$receiver", info.directBootAware)
            assertFalse("$receiver", info.exported)
        }
    }
}
