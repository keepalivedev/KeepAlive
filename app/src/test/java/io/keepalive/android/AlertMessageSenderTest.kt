package io.keepalive.android

import android.content.Context
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSmsManager

/**
 * Tests for [AlertMessageSender.sendAlertMessage] batching + single-receiver
 * registration.
 *
 * Regression guards against the pre-fix behavior where a new SMSSentReceiver
 * was registered inside the per-contact loop, causing N receivers to fire on
 * the first SMS_SENT broadcast and the remaining N-1 results to go unreported.
 */
@RunWith(RobolectricTestRunner::class)
// sendAlertMessage branches at API T (33) on registerReceiver flags.
// Pre-33 uses ContextCompat with a synthesized RECEIVER_NOT_EXPORTED
// permission — real devices accept it (manifest merger adds the perm) but
// Robolectric's sandboxed manifest doesn't, causing registerReceiver to
// throw. Production behavior there is covered via instrumented tests on
// emulators at API 22/28. Unit tests stay at T+ where the runtime APIs
// are direct.
@Config(sdk = [33, 34, 35, 36])
class AlertMessageSenderTest {

    /**
     * Reads the list of currently-registered receivers from Robolectric's
     * `ShadowApplication`. More reliable than a ContextWrapper override —
     * `ContextCompat.registerReceiver` takes different code paths per SDK
     * that can bypass overridden `registerReceiver` signatures, but all
     * paths ultimately register with the application which the shadow
     * tracks uniformly.
     */
    private fun registeredSMSSentReceiverCount(): Int {
        val shadowApp = org.robolectric.Shadows.shadowOf(appCtx as android.app.Application)
        return shadowApp.registeredReceivers.count { wrapper ->
            wrapper.broadcastReceiver is io.keepalive.android.receivers.SMSSentReceiver
        }
    }

    private val appCtx: Context = ApplicationProvider.getApplicationContext()
    private val gson = Gson()

    @Before fun seedContacts() {
        // Default: one enabled contact with a short single-part message.
        seedContacts(
            contact(phone = "+15551111111", msg = "help")
        )
    }

    // ---- helpers -----------------------------------------------------------

    private fun contact(
        phone: String,
        msg: String = "help",
        enabled: Boolean = true,
        includeLocation: Boolean = false
    ) = SMSEmergencyContactSetting(phone, msg, enabled, includeLocation)

    private fun seedContacts(vararg contacts: SMSEmergencyContactSetting) {
        val prefs = getAppSharedPreferences(appCtx)
        prefs.edit()
            .putString("PHONE_NUMBER_SETTINGS", gson.toJson(contacts.toList()))
            .commit()
    }

    private fun mockSms(
        partsBySource: Map<String, ArrayList<String>>
    ): SmsManager = mockk(relaxed = true) {
        every { divideMessage(any()) } answers {
            val src = firstArg<String>()
            partsBySource[src] ?: arrayListOf(src)
        }
    }

    // ---- tests -------------------------------------------------------------

    @Test fun `no contacts enabled means no receiver registered and no sends`() {
        seedContacts(contact("+15551111111", enabled = false))
        val sms = mockSms(emptyMap())

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        assertEquals("no receiver should register when nothing will be sent",
            0, registeredSMSSentReceiverCount())
        verify(exactly = 0) { sms.sendTextMessage(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { sms.sendMultipartTextMessage(any(), any(), any(), any(), any()) }
    }

    @Test fun `a contact without a message is sent the default one`() {
        // Settings used to save a contact without a message, and it was then skipped here
        // while the user was told that the contacts had been texted.
        val defaultMessage = appCtx.getString(R.string.default_alert_message)
        seedContacts(
            contact("+15550000001", msg = ""),
            contact("+15550000002", msg = "  ")
        )
        val sms = mockSms(emptyMap())

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        verify(exactly = 1) { sms.sendTextMessage("+15550000001", null, defaultMessage, any(), null) }
        verify(exactly = 1) { sms.sendTextMessage("+15550000002", null, defaultMessage, any(), null) }
    }

    @Test fun `blank phone is skipped entirely`() {
        seedContacts(
            contact("", msg = "help"),              // blank phone
            contact("+15550000002", msg = "real")    // OK
        )
        val sms = mockSms(mapOf("real" to arrayListOf("real")))

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        assertEquals(1, registeredSMSSentReceiverCount())
        verify(exactly = 1) { sms.sendTextMessage("+15550000002", null, "real", any(), null) }
    }

    @Test fun `single contact with single-part message registers one receiver and sends once`() {
        val sms = mockSms(mapOf("help" to arrayListOf("help")))

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        assertEquals("exactly one SMSSentReceiver should be registered per batch",
            1, registeredSMSSentReceiverCount())
        verify(exactly = 1) { sms.sendTextMessage("+15551111111", null, "help", any(), null) }
        verify(exactly = 0) { sms.sendMultipartTextMessage(any(), any(), any(), any(), any()) }
    }

    @Test fun `single contact with multi-part message uses sendMultipart with one PI per part`() {
        seedContacts(contact("+15551111111", msg = "long message"))
        val sms = mockSms(mapOf("long message" to arrayListOf("long ", "message")))

        val partsSlot = slot<ArrayList<String>>()
        val pisSlot = slot<ArrayList<android.app.PendingIntent>>()

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        verify(exactly = 1) {
            sms.sendMultipartTextMessage(
                eq("+15551111111"),
                isNull(),
                capture(partsSlot),
                capture(pisSlot),
                isNull()
            )
        }
        assertEquals(2, partsSlot.captured.size)
        assertEquals("one PendingIntent per part, all the same", 2, pisSlot.captured.size)
        assertSame(pisSlot.captured[0], pisSlot.captured[1])
    }

    @Test fun `multiple contacts register a single receiver, not one per contact`() {
        // This is the fix: before, the receiver was registered inside the loop
        // (one per contact). With 3 contacts we'd see 3 registrations. After
        // the fix we should see exactly 1.
        seedContacts(
            contact("+15550000001"),
            contact("+15550000002"),
            contact("+15550000003")
        )
        val sms = mockSms(mapOf("help" to arrayListOf("help")))

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        assertEquals("exactly ONE receiver per batch — not one per contact",
            1, registeredSMSSentReceiverCount())
        verify(exactly = 3) { sms.sendTextMessage(any(), any(), any(), any(), any()) }
    }

    @Test fun `null smsManager short-circuits with no sends and no receiver`() {
        AlertMessageSender(appCtx, smsManager = null).sendAlertMessage()
        assertEquals(0, registeredSMSSentReceiverCount())
    }

    @Test fun `mix of single-part and multi-part contacts produces one receiver`() {
        // expectedBroadcasts should be the sum across contacts (1 + 2 = 3).
        // We verify the receiver registration count and the send call counts;
        // the SMSSentReceiver counter itself is covered in SMSSentReceiverTest.
        seedContacts(
            contact("+15550000001", msg = "short"),
            contact("+15550000002", msg = "long one")
        )
        val sms = mockSms(mapOf(
            "short" to arrayListOf("short"),
            "long one" to arrayListOf("long ", "one")
        ))

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        assertEquals(1, registeredSMSSentReceiverCount())
        verify(exactly = 1) { sms.sendTextMessage("+15550000001", null, "short", any(), null) }
        verify(exactly = 1) { sms.sendMultipartTextMessage("+15550000002", null, any(), any(), null) }
    }

    @Test fun `test warning message is sent first and does not use sentIntent`() {
        val sms = mockSms(mapOf("help" to arrayListOf("help")))

        AlertMessageSender(appCtx, sms).sendAlertMessage(testWarningMessage = "about to test")

        // Warning first, with null sentIntent; then the real alert.
        verify(exactly = 1) {
            sms.sendTextMessage("+15551111111", null, "about to test", isNull(), isNull())
        }
        verify(exactly = 1) {
            sms.sendTextMessage("+15551111111", null, "help", any(), isNull())
        }
    }

    // ---- SEND_SMS permission denied ----------------------------------------
    //
    // Production code does not pre-check Manifest.permission.SEND_SMS — it
    // relies on `SmsManager.sendTextMessage(...)` throwing SecurityException,
    // which the per-contact try/catch swallows after posting a failure
    // notification. These tests pin that contract: a denied SEND_SMS at the
    // OS level surfaces as an exception from the SmsManager call, the alert
    // path keeps running (other contacts still attempt), and the user gets
    // a status notification telling them the alert didn't go.

    @Test fun `SecurityException from sendTextMessage posts the failure notification`() {
        val sms = mockSms(mapOf("help" to arrayListOf("help")))
        every {
            sms.sendTextMessage(any(), any(), any(), any(), any())
        } throws SecurityException("SEND_SMS denied")

        // POST_NOTIFICATIONS needed on T+ for the failure notification to surface.
        org.robolectric.Shadows.shadowOf(appCtx as android.app.Application)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
        nm.cancelAll()

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        val active = nm.activeNotifications
        assertEquals("a failure notification must be posted when SMS send throws",
            1, active.size)
        assertEquals(AppController.SMS_ALERT_SENT_NOTIFICATION_ID, active[0].id)
    }

    @Test fun `SecurityException from one contact does not stop the loop`() {
        // First contact's send throws (e.g. a particular number triggers
        // carrier-blocked exception); second contact must still attempt.
        seedContacts(
            contact("+15550000001"),
            contact("+15550000002")
        )
        val sms = mockSms(mapOf("help" to arrayListOf("help")))
        every {
            sms.sendTextMessage("+15550000001", any(), any(), any(), any())
        } throws SecurityException("blocked")

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        verify(exactly = 1) { sms.sendTextMessage("+15550000001", null, "help", any(), null) }
        verify(exactly = 1) { sms.sendTextMessage("+15550000002", null, "help", any(), null) }
    }

    // ---- Location SMS and test warning --------------------------------------
    //
    // A single-part sendTextMessage drops an oversized message without throwing,
    // so these use the real SmsManager to let the real encoder pick the encoding
    // and the split, rather than a stubbed divideMessage.

    // an explicit sub id, because the default manager resolves its id through
    //  the telephony service, which Robolectric doesn't have
    private fun realSmsManager() = SmsManager.getSmsManagerForSubscriptionId(1)

    private fun sendLocationMessage(text: String): ShadowSmsManager {
        seedContacts(contact("+15551111111", includeLocation = true))
        val sms = realSmsManager()
        AlertMessageSender(appCtx, sms).sendLocationAlertMessage(text)
        return shadowOf(sms)
    }

    private fun assertMultipartHolds(text: String, shadow: ShadowSmsManager) {
        val params = shadow.lastSentMultipartTextMessageParams
        assertNotNull("must go out as multipart", params)
        assertTrue("expected more than one part, got ${params.parts.size}", params.parts.size > 1)
        assertEquals("no text may be lost in the split", text, params.parts.joinToString(""))
    }

    private fun assertSentAsMultipart(text: String, shadow: ShadowSmsManager) {
        assertNull("must not go out as a single SMS", shadow.lastSentTextMessageParams)
        assertMultipartHolds(text, shadow)
    }

    private fun assertSentAsSinglePart(text: String, shadow: ShadowSmsManager) {
        assertNull("must not go out as multipart", shadow.lastSentMultipartTextMessageParams)
        assertEquals(text, shadow.lastSentTextMessageParams.text)
    }

    @Test fun `translated location message over the UCS-2 limit goes out as multipart`() {
        val text = "GPS координаты: (41.87811, -87.62980). Точность (m): 15. " +
                "Приблизительный адрес: ул. Тверская, 1, Москва. "

        assertSentAsMultipart(text, sendLocationMessage(text))
    }

    @Test fun `one non-GSM character in the address makes an English location message multipart`() {
        // 118 characters would fit a GSM-7 SMS; the ã forces UCS-2, whose limit is 70
        val text = "GPS Coordinates: (41.87811, -87.62980). Accuracy (m): 15. " +
                "Possible address: Rua São João, 100, São Paulo, SP, Brasil. "

        assertSentAsMultipart(text, sendLocationMessage(text))
    }

    @Test fun `GSM-7 location message over 160 characters goes out as multipart`() {
        val text = "GPS Coordinates: (41.87811, -87.62980). Accuracy (m): 15. Possible address: " +
                "12345 North Martin Luther King Junior Boulevard, Apartment 1234, " +
                "San Francisco, CA 94102, USA. "

        assertSentAsMultipart(text, sendLocationMessage(text))
    }

    @Test fun `short location message goes out as a single part`() {
        val text = "GPS Coordinates: (41.87811, -87.62980). Accuracy (m): 15. " +
                "Possible address: 123 Main St, Chicago, IL 60601, USA. "

        assertSentAsSinglePart(text, sendLocationMessage(text))
    }

    @Test fun `short UCS-2 location message goes out as a single part`() {
        val text = "Невозможно определить местоположение"

        assertSentAsSinglePart(text, sendLocationMessage(text))
    }

    // ---- divideMessage refused ---------------------------------------------

    private val longUcs2Text = "GPS координаты: (41.87811, -87.62980). Точность (m): 15. " +
            "Приблизительный адрес: ул. Тверская, 1, Москва. "

    // what divideMessage did on a Pixel 8 Pro without READ_PHONE_STATE, for UCS-2 text over
    //  70 characters
    private fun smsWithoutPhoneState(): SmsManager = mockk(relaxed = true) {
        every { divideMessage(any()) } throws SecurityException("getGroupIdLevel1")
    }

    private fun assertSplitHolds(text: String, parts: List<String>) {
        assertTrue("expected more than one part, got ${parts.size}", parts.size > 1)
        assertEquals("no text may be lost in the split", text, parts.joinToString(""))
        assertTrue("every part must fit an SMS in any encoding", parts.all { it.length <= 66 })
    }

    @Test fun `location message still goes out when divideMessage is refused`() {
        seedContacts(contact("+15551111111", includeLocation = true))
        val sms = smsWithoutPhoneState()
        val parts = slot<ArrayList<String>>()

        AlertMessageSender(appCtx, sms).sendLocationAlertMessage(longUcs2Text)

        verify(exactly = 1) { sms.sendMultipartTextMessage("+15551111111", null, capture(parts), null, null) }
        assertSplitHolds(longUcs2Text, parts.captured)
    }

    @Test fun `alert message still goes out when divideMessage is refused`() {
        seedContacts(contact("+15551111111", msg = longUcs2Text))
        val sms = smsWithoutPhoneState()
        val parts = slot<ArrayList<String>>()
        val sentIntents = slot<ArrayList<android.app.PendingIntent>>()

        AlertMessageSender(appCtx, sms).sendAlertMessage()

        verify(exactly = 1) {
            sms.sendMultipartTextMessage("+15551111111", null, capture(parts), capture(sentIntents), null)
        }
        assertSplitHolds(longUcs2Text, parts.captured)
        assertEquals("one sent result is expected per part", parts.captured.size, sentIntents.captured.size)
        assertEquals(1, registeredSMSSentReceiverCount())
    }

    @Test fun `test warning and alert both go out when divideMessage is refused`() {
        seedContacts(contact("+15551111111", msg = longUcs2Text))
        val sms = smsWithoutPhoneState()
        val warning = longUcs2Text + "Это тест."
        val warningParts = slot<ArrayList<String>>()

        AlertMessageSender(appCtx, sms).sendAlertMessage(testWarningMessage = warning)

        verify(exactly = 1) { sms.sendMultipartTextMessage("+15551111111", null, capture(warningParts), null, null) }
        assertSplitHolds(warning, warningParts.captured)
        verify(exactly = 1) { sms.sendMultipartTextMessage("+15551111111", null, any(), match { it.isNotEmpty() }, null) }
    }

    @Test fun `splitting without divideMessage keeps an emoji in one part`() {
        // the emoji's two UTF-16 units fall either side of the 66 unit limit
        val text = "a".repeat(65) + "😀" + "b".repeat(10)
        seedContacts(contact("+15551111111", includeLocation = true))
        val sms = smsWithoutPhoneState()
        val parts = slot<ArrayList<String>>()

        AlertMessageSender(appCtx, sms).sendLocationAlertMessage(text)

        verify(exactly = 1) { sms.sendMultipartTextMessage("+15551111111", null, capture(parts), null, null) }
        assertSplitHolds(text, parts.captured)
        assertTrue("a part must not end halfway through an emoji",
            parts.captured.none { it.last().isHighSurrogate() })
    }

    @Test fun `test warning over the UCS-2 limit goes out as multipart`() {
        val warning = "Следующие сообщения являются тестом из приложения Keep Alive. " +
                "Пожалуйста, подтвердите получение!"
        val sms = realSmsManager()

        AlertMessageSender(appCtx, sms).sendAlertMessage(testWarningMessage = warning)

        val shadow = shadowOf(sms)
        assertMultipartHolds(warning, shadow)
        assertTrue("the warning must stay out of the batch's SMS_SENT count",
            shadow.lastSentMultipartTextMessageParams.sentIntents.isNullOrEmpty())
        assertEquals("the alert itself must still go out",
            "help", shadow.lastSentTextMessageParams.text)
    }
}
