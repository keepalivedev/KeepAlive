package io.keepalive.android

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import io.keepalive.android.receivers.AlertSmsRetryReceiver
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager
import org.robolectric.util.ReflectionHelpers

/**
 * Which SIM an alert is sent with. A phone with two SIMs can have none of them set for SMS
 * ("Ask every time"). Since Android 10 a text that doesn't name a SIM then fails right away
 * when it is sent from the background, so every alert failed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 36])
class SmsSimChoiceTest {

    private val UTILITY_FUNCTIONS_KT = "io.keepalive.android.UtilityFunctionsKt"

    private val appCtx: Context = ApplicationProvider.getApplicationContext()
    private val none = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private val ready = TelephonyManager.SIM_STATE_READY

    // the subscription each text was sent with, and the text
    private val sent = mutableListOf<Pair<Int, String>>()

    // the SMS manager that doesn't name a SIM. its subscription is the one Android would use
    private val plain = smsManager(none)

    private val telephony: TelephonyManager = mockk(relaxed = true)
    private val subscriptions: SubscriptionManager = mockk(relaxed = true)

    private val context = object : ContextWrapper(appCtx) {
        override fun getSystemService(name: String): Any? = when (name) {
            getSystemServiceName(SmsManager::class.java) -> plain
            Context.TELEPHONY_SERVICE -> telephony
            Context.TELEPHONY_SUBSCRIPTION_SERVICE -> subscriptions
            else -> super.getSystemService(name)
        }
    }

    @Before fun setUp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            every { plain.createForSubscriptionId(any()) } answers { smsManager(firstArg()) }
        }
        setUpSims(ready to 5, ready to 7)

        getAppSharedPreferences(appCtx).edit()
            .putBoolean(PrefKeys.ENABLED, true)
            .putString(PrefKeys.PHONE_NUMBER_SETTINGS, Gson().toJson(
                listOf(SMSEmergencyContactSetting("+15550000001", "help", true, true))))
            .commit()
    }

    // ---- helpers -----------------------------------------------------------

    private fun smsManager(subscriptionId: Int): SmsManager = mockk(relaxed = true) {
        every { getSubscriptionId() } returns subscriptionId
        every { divideMessage(any()) } answers { arrayListOf(firstArg<String>()) }
        every { sendTextMessage(any(), any(), any(), any(), any()) } answers {
            sent.add(subscriptionId to thirdArg())
        }
    }

    // the state and the subscription of each slot
    private fun setUpSims(vararg sims: Pair<Int, Int>) {
        every { telephony.phoneCount } returns sims.size
        sims.forEachIndexed { slot, (state, subscriptionId) ->
            every { telephony.getSimState(slot) } returns state
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                every { subscriptions.getSubscriptionIds(slot) } returns intArrayOf(subscriptionId)
            }
        }
    }

    private fun sendAlert(alertAt: Long = System.currentTimeMillis()) =
        AlertMessageSender(context).sendAlertMessage(alertAt = alertAt)

    // ---- no SIM is set for SMS ---------------------------------------------

    @Test fun `an alert names a SIM when none is set for SMS`() {
        sendAlert()

        assertEquals(listOf(5 to "help"), sent)
    }

    @Test fun `an alert names a SIM on Android 10 and 11 too`() {
        val sdk = Build.VERSION.SDK_INT
        mockkStatic(SmsManager::class)
        every { SmsManager.getDefault() } returns plain
        every { SmsManager.getSmsManagerForSubscriptionId(any()) } answers { smsManager(firstArg()) }
        try {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.Q)
            assertEquals(5, getSMSManager(context)?.subscriptionId)
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
            unmockkStatic(SmsManager::class)
        }
    }

    @Test fun `a SIM that can't be used is passed over`() {
        setUpSims(TelephonyManager.SIM_STATE_PIN_REQUIRED to 5, ready to 7)

        sendAlert()

        assertEquals(listOf(7 to "help"), sent)
    }

    @Test fun `a slot without a SIM is passed over`() {
        setUpSims(ready to none, ready to 7)

        sendAlert()

        assertEquals(listOf(7 to "help"), sent)
    }

    // neither SIM is ready in airplane mode. with a SIM the error is that the radio is off, and
    //  that is retried for a day. without one it is an unknown error that is soon given up on
    @Test fun `an alert names a SIM in airplane mode too`() {
        setUpSims(TelephonyManager.SIM_STATE_NOT_READY to 5, TelephonyManager.SIM_STATE_NOT_READY to 7)

        sendAlert()

        assertEquals(listOf(5 to "help"), sent)
    }

    @Test fun `the location names a SIM`() {
        AlertMessageSender(context).sendLocationAlertMessage("at home", System.currentTimeMillis())

        assertEquals(listOf(5 to "at home"), sent)
    }

    @Test fun `a retry looks for a SIM again`() {
        sendFailedAlert()
        setUpSims(TelephonyManager.SIM_STATE_ABSENT to none, ready to 7)

        AlertSmsRetryReceiver().onReceive(context, Intent())

        assertEquals(listOf(7 to "help"), sent)
    }

    @Test fun `a retry before the first unlock names a SIM`() {
        sendFailedAlert()
        syncPrefsToDeviceProtectedStorage(appCtx)

        mockkStatic(UTILITY_FUNCTIONS_KT)
        every { isUserUnlocked(any()) } returns false
        every { getAppSharedPreferences(any()) } answers { getDeviceProtectedPreferences(firstArg()) }
        try {
            AlertSmsRetryReceiver().onReceive(context, Intent())
        } finally {
            unmockkStatic(UTILITY_FUNCTIONS_KT)
        }

        assertEquals(listOf(5 to "help"), sent)
    }

    private fun sendFailedAlert() {
        val alertAt = System.currentTimeMillis()
        sendAlert(alertAt)
        AlertSmsQueue.onResult(context, alertAt, index = 0, attempt = 1, parts = 1,
            resultCode = SmsManager.RESULT_ERROR_RADIO_OFF)
        sent.clear()
    }

    // ---- nothing changes ---------------------------------------------------

    @Test fun `with one SIM the choice is left to Android`() {
        every { plain.subscriptionId } returns 5
        setUpSims(ready to 5)

        assertSame(plain, getSMSManager(context))
    }

    @Test fun `the SIM that is set for SMS is used`() {
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)

        sendAlert()

        assertEquals(listOf(7 to "help"), sent)
    }

    @Test fun `without any subscription the alert is still attempted`() {
        setUpSims(ready to none, ready to none)
        every { subscriptions.getSubscriptionIds(1) } returns null

        sendAlert()

        assertEquals(listOf(none to "help"), sent)
    }

    @Test fun `an error while looking for a SIM does not stop the alert`() {
        every { subscriptions.getSubscriptionIds(any()) } throws SecurityException("no access")

        sendAlert()

        assertEquals(listOf(none to "help"), sent)
    }

    @Test fun `an error while asking for Android's choice leaves it to Android`() {
        every { plain.subscriptionId } throws UnsupportedOperationException("no SMS")

        assertSame(plain, getSMSManager(context))
    }

    // Android 9 and older send with the first SIM by themselves, and asking for the
    //  subscription there can open a dialog
    @Test @Config(sdk = [28]) fun `Android 9 is left alone`() {
        mockkStatic(SmsManager::class)
        every { SmsManager.getDefault() } returns plain
        try {
            assertSame(plain, getSMSManager(context))
            verify(exactly = 0) { plain.subscriptionId }
        } finally {
            unmockkStatic(SmsManager::class)
        }
    }
}
