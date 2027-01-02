package io.keepalive.android

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * Pins [canSimSendSms], which decides whether the user is warned that no SMS alert can go
 * out (issue #260). It has to be sure before it says so: null means that it isn't.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36])
class CanSimSendSmsTest {

    private val appCtx: Context = ApplicationProvider.getApplicationContext()
    private val telephony =
        shadowOf(appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)

    @Before fun setUp() {
        shadowOf(appCtx.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
    }

    // the clock starts at zero for every test
    private var hasJustStarted = false

    private fun setSlots(vararg states: Int) {
        ShadowSystemClock.advanceBy(
            if (hasJustStarted) Duration.ofMinutes(1) else Duration.ofHours(1))

        telephony.setPhoneCount(states.size)
        telephony.setActiveModemCount(states.size)
        states.forEachIndexed { slot, state -> telephony.setSimState(slot, state) }
    }

    // the SIM that is set for SMS
    private fun setSmsSim(state: Int) {
        val manager = mockk<TelephonyManager> { every { simState } returns state }
        telephony.setTelephonyManagerForSubscriptionId(5, manager)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(5)
    }

    private fun setAirplaneMode() {
        Settings.Global.putInt(appCtx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 1)
    }

    @Test fun `a SIM that is ready can send`() {
        setSlots(TelephonyManager.SIM_STATE_READY)
        assertEquals(true, canSimSendSms(appCtx))
    }

    @Test fun `a phone without a SIM can't send`() {
        setSlots(TelephonyManager.SIM_STATE_ABSENT)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `a SIM that is locked or blocked can't send`() {
        for (state in listOf(
            TelephonyManager.SIM_STATE_PIN_REQUIRED,
            TelephonyManager.SIM_STATE_PUK_REQUIRED,
            TelephonyManager.SIM_STATE_NETWORK_LOCKED,
            TelephonyManager.SIM_STATE_PERM_DISABLED,
            TelephonyManager.SIM_STATE_CARD_IO_ERROR,
            TelephonyManager.SIM_STATE_CARD_RESTRICTED
        )) {
            setSlots(state)
            assertEquals("state $state", false, canSimSendSms(appCtx))
        }
    }

    @Test fun `a device without a modem can't send`() {
        shadowOf(appCtx.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, false)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `an unknown state is not a reason to warn`() {
        setSlots(TelephonyManager.SIM_STATE_UNKNOWN)
        assertNull(canSimSendSms(appCtx))
    }

    // ---- two SIMs, eSIM ----------------------------------------------------

    @Test fun `an empty second slot doesn't matter`() {
        setSlots(TelephonyManager.SIM_STATE_READY, TelephonyManager.SIM_STATE_ABSENT)
        assertEquals(true, canSimSendSms(appCtx))
    }

    @Test fun `an eSIM can be the one that sends`() {
        setSlots(TelephonyManager.SIM_STATE_ABSENT, TelephonyManager.SIM_STATE_READY)
        assertEquals(true, canSimSendSms(appCtx))
    }

    @Test fun `no SIM and an eSIM without a profile can't send`() {
        // Android never reports the eSIM as absent then, so for the phone as a whole the
        //  state is only unknown
        setSlots(TelephonyManager.SIM_STATE_ABSENT, TelephonyManager.SIM_STATE_NOT_READY)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `a locked SIM next to an empty slot can't send`() {
        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_ABSENT)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `one slot that is unknown is enough to not be sure`() {
        setSlots(TelephonyManager.SIM_STATE_ABSENT, TelephonyManager.SIM_STATE_UNKNOWN)
        assertNull(canSimSendSms(appCtx))
    }

    @Test fun `the SIM that is set for SMS has to work, not just any`() {
        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_READY)
        setSmsSim(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `a locked SIM doesn't matter when the other one is set for SMS`() {
        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_READY)
        setSmsSim(TelephonyManager.SIM_STATE_READY)
        assertEquals(true, canSimSendSms(appCtx))
    }

    @Test fun `all slots count when the SIM that is set for SMS can't be found`() {
        setSmsSim(TelephonyManager.SIM_STATE_UNKNOWN)

        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_ABSENT)
        assertEquals(false, canSimSendSms(appCtx))

        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_READY)
        assertEquals(true, canSimSendSms(appCtx))
    }

    @Test
    @Config(sdk = [23, 25])
    fun `an older Android can't tell which of two SIMs it means`() {
        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_READY)
        assertNull(canSimSendSms(appCtx))

        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test
    @Config(sdk = [25])
    fun `Android 7 gives the state of the SIM for calls, even when asked about the other one`() {
        for (state in listOf(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_READY)) {
            setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_READY)
            setSmsSim(state)
            assertNull("state $state", canSimSendSms(appCtx))
        }
    }

    // ---- states that pass --------------------------------------------------

    @Test fun `a SIM that is still missing right after a start can turn up`() {
        hasJustStarted = true

        for (state in listOf(TelephonyManager.SIM_STATE_ABSENT, TelephonyManager.SIM_STATE_NOT_READY)) {
            setSlots(state)
            assertNull("state $state", canSimSendSms(appCtx))
        }
    }

    @Test fun `a SIM that waits for its PIN does so right after a start`() {
        hasJustStarted = true

        setSlots(TelephonyManager.SIM_STATE_PIN_REQUIRED)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `a SIM that is switched off can't send`() {
        setSlots(TelephonyManager.SIM_STATE_NOT_READY)
        assertEquals(false, canSimSendSms(appCtx))
    }

    @Test fun `airplane mode can be why the SIM is not ready`() {
        setAirplaneMode()
        setSlots(TelephonyManager.SIM_STATE_NOT_READY)
        assertNull(canSimSendSms(appCtx))

        // but not why there is none
        setSlots(TelephonyManager.SIM_STATE_ABSENT)
        assertEquals(false, canSimSendSms(appCtx))
    }

    // ---- who is warned -----------------------------------------------------

    private fun putContact(isEnabled: Boolean) {
        getAppSharedPreferences(appCtx).edit().putString(PrefKeys.PHONE_NUMBER_SETTINGS,
            """[{"phoneNumber":"5550100","alertMessage":"x","isEnabled":$isEnabled,"includeLocation":false}]""")
            .commit()
    }

    @Test fun `only an enabled SMS contact needs a SIM`() {
        val prefs = getAppSharedPreferences(appCtx)
        assertFalse(hasEnabledSmsContact(prefs))

        putContact(isEnabled = false)
        assertFalse(hasEnabledSmsContact(prefs))

        putContact(isEnabled = true)
        assertTrue(hasEnabledSmsContact(prefs))
    }
}
